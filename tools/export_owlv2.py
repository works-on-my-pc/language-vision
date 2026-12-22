#!/usr/bin/env python3
"""Build the 640 px OWLv2 model with fixed queries for the Android app."""

import argparse
from pathlib import Path

import torch
from torch import nn
from transformers import Owlv2ForObjectDetection, Owlv2Processor


MODEL_ID = "google/owlv2-base-patch16-ensemble"
SIZE = 640
PATCH_SIZE = 16
ROOT = Path(__file__).resolve().parents[1]
VOCABULARY = ROOT / "app/src/main/assets/owlv2_vocabulary.txt"


class ImageDetector(nn.Module):
    def __init__(self, model, text_embeddings):
        super().__init__()
        self.vision = model.owlv2.vision_model
        self.layer_norm = model.layer_norm
        self.class_head = model.class_head
        self.box_head = model.box_head
        embeddings = self.vision.embeddings
        patches = (SIZE // embeddings.patch_size) ** 2
        placeholder = embeddings.class_embedding.new_empty((1, patches + 1, embeddings.embed_dim))
        positions = embeddings.interpolate_pos_encoding(placeholder, SIZE, SIZE)
        embeddings.position_embedding = nn.Embedding.from_pretrained(positions[0].detach())
        embeddings.position_ids = torch.arange(patches + 1).unsqueeze(0)
        self.register_buffer("queries", nn.functional.normalize(text_embeddings, dim=-1).unsqueeze(0))
        self.register_buffer("box_bias", model.compute_box_bias(SIZE // embeddings.patch_size,
                                                               SIZE // embeddings.patch_size))

    def forward(self, image, patches):
        embedded = self.vision.embeddings(image)
        selected = embedded.index_select(1, patches)
        hidden = self.vision.encoder(self.vision.pre_layernorm(selected)).last_hidden_state
        tokens = self.vision.post_layernorm(hidden)
        features = self.layer_norm(tokens[:, 1:] * tokens[:, :1])
        logits, _ = self.class_head(features, self.queries, None)
        bias = self.box_bias.index_select(0, patches[1:] - 1)
        boxes = torch.sigmoid(self.box_head(features) + bias)
        return boxes, torch.sigmoid(logits)



def quantize_attention_scores(path, layer_count):
    """Use integer dot products for QK, then return FP32 logits to Softmax."""
    import onnx
    from onnx import helper

    model = onnx.load(path)
    nodes = []
    converted = 0
    for node in model.graph.node:
        if node.op_type != "MatMul" or not node.name.endswith("/self_attn/MatMul"):
            nodes.append(node)
            continue

        # Q and K depend on the image, so infer their ranges on each scan.
        prefix = node.name + "/"
        values, scales, zeros = [], [], []
        for index, tensor in enumerate(node.input):
            values.append(f"{prefix}Input{index}")
            scales.append(f"{prefix}Scale{index}")
            zeros.append(f"{prefix}Zero{index}")
            nodes.append(helper.make_node(
                "DynamicQuantizeLinear", [tensor], [values[-1], scales[-1], zeros[-1]],
                name=f"{prefix}Quantize{index}",
            ))
        nodes.append(helper.make_node(
            "MatMulIntegerToFloat", values + scales + zeros, list(node.output),
            name=f"{prefix}DotProduct", domain="com.microsoft",
        ))
        converted += 1

    if converted != layer_count:
        raise ValueError(f"Expected {layer_count} attention score products, found {converted}.")
    if not any(opset.domain == "com.microsoft" for opset in model.opset_import):
        model.opset_import.append(helper.make_opsetid("com.microsoft", 1))
    del model.graph.node[:]
    model.graph.node.extend(nodes)
    onnx.checker.check_model(model, full_check=True)
    onnx.save(model, path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--method", choices=("fp32", "int8"), default="int8")
    args = parser.parse_args()
    torch.set_num_threads(6)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    prompts = [f"a photo of a {line.split('|')[1]}" for line in VOCABULARY.read_text(encoding="utf-8").splitlines()]
    processor = Owlv2Processor.from_pretrained(MODEL_ID)
    model = Owlv2ForObjectDetection.from_pretrained(MODEL_ID, attn_implementation="sdpa").eval()
    tokens = processor.tokenizer(prompts, padding="max_length", return_tensors="pt")
    source = args.output if args.method == "fp32" else args.output.with_suffix(".fp32.onnx")
    with torch.no_grad():
        text_embeddings = model.owlv2.get_text_features(**tokens).pooler_output
        detector = ImageDetector(model, text_embeddings).eval()
        edge = SIZE // PATCH_SIZE
        grid = torch.arange(1, edge * edge + 1).reshape(edge, edge)
        sample = torch.cat((torch.zeros(1, dtype=torch.long), grid[:, :26].flatten()))
        torch.onnx.export(
            detector, (torch.zeros(1, 3, SIZE, SIZE), sample), source,
            input_names=["image", "patches"], output_names=["boxes", "scores"],
            dynamic_axes={"patches": {0: "token_count"}, "boxes": {1: "patch_count"}, "scores": {1: "patch_count"}},
            opset_version=17, dynamo=False,
        )

    if args.method == "int8":
        import onnx
        from onnxruntime.quantization import QuantType, quantize_dynamic

        graph = onnx.load(source, load_external_data=False).graph
        weights = {tensor.name for tensor in graph.initializer}
        encoder_layers = [node.name for node in graph.node if node.op_type == "MatMul"
                          and "/encoder/" in node.name and node.input[1] in weights]
        if not encoder_layers:
            raise ValueError("No encoder weight matrices found for quantization.")

        quantize_dynamic(
            source, args.output, per_channel=True, weight_type=QuantType.QInt8,
            nodes_to_quantize=encoder_layers,
            extra_options={"MatMulConstBOnly": True},
        )
        quantize_attention_scores(args.output, len(detector.vision.encoder.layers))


if __name__ == "__main__":
    main()
