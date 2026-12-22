package com.bluegrain.languagevision;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

final class Words {
    private static final Map<String, String[]> COCO = new HashMap<>();

    static {
        String vocabulary = """
                person|la persona|la personne
                bicycle|la bicicleta|le vélo
                car|el coche|la voiture
                motorcycle|la motocicleta|la moto
                airplane|el avión|l’avion
                bus|el autobús|le bus
                train|el tren|le train
                truck|el camión|le camion
                boat|el barco|le bateau
                traffic light|el semáforo|le feu de circulation
                fire hydrant|la boca de incendios|la borne d’incendie
                stop sign|la señal de alto|le panneau stop
                parking meter|el parquímetro|le parcmètre
                bench|el banco|le banc
                bird|el pájaro|l’oiseau
                cat|el gato|le chat
                dog|el perro|le chien
                horse|el caballo|le cheval
                sheep|la oveja|le mouton
                cow|la vaca|la vache
                elephant|el elefante|l’éléphant
                bear|el oso|l’ours
                zebra|la cebra|le zèbre
                giraffe|la jirafa|la girafe
                backpack|la mochila|le sac à dos
                umbrella|el paraguas|le parapluie
                handbag|el bolso|le sac à main
                tie|la corbata|la cravate
                suitcase|la maleta|la valise
                frisbee|el disco volador|le frisbee
                skis|los esquís|les skis
                snowboard|la tabla de snowboard|le snowboard
                sports ball|la pelota|le ballon
                kite|la cometa|le cerf-volant
                baseball bat|el bate de béisbol|la batte de baseball
                baseball glove|el guante de béisbol|le gant de baseball
                skateboard|la patineta|le skateboard
                surfboard|la tabla de surf|la planche de surf
                tennis racket|la raqueta de tenis|la raquette de tennis
                bottle|la botella|la bouteille
                wine glass|la copa de vino|le verre à vin
                cup|la taza|la tasse
                fork|el tenedor|la fourchette
                knife|el cuchillo|le couteau
                spoon|la cuchara|la cuillère
                bowl|el cuenco|le bol
                banana|la banana|la banane
                apple|la manzana|la pomme
                sandwich|el sándwich|le sandwich
                orange|la naranja|l’orange
                broccoli|el brócoli|le brocoli
                carrot|la zanahoria|la carotte
                hot dog|el perrito caliente|le hot-dog
                pizza|la pizza|la pizza
                donut|la dona|le beignet
                cake|el pastel|le gâteau
                chair|la silla|la chaise
                couch|el sofá|le canapé
                potted plant|la planta en maceta|la plante en pot
                bed|la cama|le lit
                dining table|la mesa de comedor|la table à manger
                toilet|el inodoro|les toilettes
                tv|el televisor|le téléviseur
                laptop|la computadora portátil|l’ordinateur portable
                mouse|el ratón|la souris
                remote|el control remoto|la télécommande
                keyboard|el teclado|le clavier
                cell phone|el teléfono móvil|le téléphone portable
                microwave|el microondas|le micro-ondes
                oven|el horno|le four
                toaster|la tostadora|le grille-pain
                sink|el fregadero|l’évier
                refrigerator|el refrigerador|le réfrigérateur
                book|el libro|le livre
                clock|el reloj|l’horloge
                vase|el jarrón|le vase
                scissors|las tijeras|les ciseaux
                teddy bear|el oso de peluche|l’ours en peluche
                hair drier|el secador de pelo|le sèche-cheveux
                toothbrush|el cepillo de dientes|la brosse à dents
                """;
        for (String line : vocabulary.strip().split("\n")) {
            String[] entry = line.split("\\|");
            COCO.put(entry[0], entry);
        }
        COCO.put("tvmonitor", COCO.get("tv"));
        COCO.put("sofa", COCO.get("couch"));
        COCO.put("aeroplane", COCO.get("airplane"));
        COCO.put("diningtable", COCO.get("dining table"));
        COCO.put("pottedplant", COCO.get("potted plant"));
        COCO.put("motorbike", COCO.get("motorcycle"));
    }

    private Words() {}

    static String noun(Vision.Detection object, String language) {
        String supplied = object.translations().get(language);
        if (supplied != null) return supplied;
        if ("en".equals(language)) return object.label();
        String[] match = COCO.get(object.label().toLowerCase(Locale.ROOT));
        return match == null ? "" : match["fr".equals(language) ? 2 : 1];
    }

    static String action(Vision.Action action, String language) {
        if (action == null) return "";
        if ("en".equals(language)) return action.label();
        return action.translations().getOrDefault(language, "");
    }
}
