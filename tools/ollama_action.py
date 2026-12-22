"""Action-stage plugin for a vision model already installed in a local Ollama server."""

import json
import os
from urllib.request import Request, urlopen

LANGUAGES = {"es": "Spanish", "fr": "French", "en": "English"}

SCHEMA = {
    "type": "object",
    "properties": {
        "label": {"type": ["string", "null"]},
        "translation": {"type": ["string", "null"]},
    },
    "required": ["label", "translation"],
}


def action(request):
    model = request.get("model") or os.environ.get("LANGUAGE_VISION_OLLAMA_MODEL")
    if not model:
        raise ValueError("Set the model ID in the app or LANGUAGE_VISION_OLLAMA_MODEL")
    frames = request["frames"]
    target = request["target"]
    language = request.get("language", "en")
    # Limit image tokens for latency. Include the final frame used to detect the target.
    indices = sorted({0, len(frames) // 2, len(frames) - 1})
    selected = [frames[index] for index in indices]
    prompt = (
        "These are consecutive images in time order. "
        f"Their timestamps in ms are {[frame['time_ms'] for frame in selected]}. "
        f"Describe the clearly visible action of the {target['label']} "
        f"inside normalized [left, top, right, bottom] box {target['box']} in the final image. "
        "Use one short English phrase. Consider that the camera itself may move. "
        "If you cannot identify the same object or see a clear action, return null for both fields. "
        f"Translate the action into {LANGUAGES.get(language, 'English')}."
    )
    body = {
        "model": model,
        "messages": [{"role": "user", "content": prompt, "images": [frame["jpeg"] for frame in selected]}],
        "stream": False,
        "format": SCHEMA,
        "options": {"temperature": 0, "num_predict": 80},
    }
    endpoint = os.environ.get("LANGUAGE_VISION_OLLAMA_URL", "http://127.0.0.1:11434")
    message = Request(endpoint.rstrip("/") + "/api/chat", json.dumps(body).encode(),
                      {"Content-Type": "application/json"}, method="POST")
    with urlopen(message, timeout=27) as response:
        result = json.loads(json.load(response)["message"]["content"])
    label = result["label"]
    if not label:
        return None
    translation = result["translation"]
    return {"label": label, "translations": {language: translation} if translation else {}}
