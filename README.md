# Prius Cockpit

Tableau de bord Android gratuit et hors ligne pour la Toyota Prius 2 (2005), pensé pour un adaptateur Vgate iCar Pro BLE 4.0 et un mélange E85 / SP95-E10.

![Compteur en zone POWER](docs/captures/cockpit-power.png)

**État : version 0.6.** Le mode démo est complet. La connexion à la voiture est écrite et testée contre un adaptateur simulé, mais pas encore sur une vraie Prius.

## Installer l'app

1. Sur le téléphone, ouvre la [dernière version](https://github.com/raphaelsdan-lab/prius-cockpit/releases/latest).
2. Télécharge `prius-cockpit.apk`, puis ouvre-le.
3. Android demande d'autoriser l'installation depuis ton navigateur : accepte, puis reviens en arrière.

Si une mise à jour est refusée pour « conflit de signature », désinstalle l'ancienne version d'abord. Cela efface les données de l'app.

## Se connecter à la voiture

1. Contact coupé, branche le Vgate sur la prise sous le tableau de bord.
2. Appuie deux fois sur POWER sans toucher au frein (contact mis, sans READY).
3. Dans l'app : **Plus > Connexion > Chercher mon Vgate**. Ne l'associe pas dans les réglages Bluetooth du téléphone.
4. **Plus > Terminal > Lancer le relevé**, suis les consignes affichées, puis **Partager le texte** pour valider les capteurs de ta voiture.

L'app se déconnecte seule après 10 minutes sans réponse de la voiture, pour ne pas garder l'adaptateur éveillé.

## Contenu

- **Paysage :** compteur avec zones CHARGE, ÉCO et POWER, G, pédales, volant et températures. Touche l'écran pour les boutons (menus, blocage, nuit, HUD).
- **Launch control :** reconnu à l'arrêt quand le moteur est maintenu en régime (frein + accélérateur), puis chrono 0 à 50 et 0 à 100. L'app observe, elle ne commande rien.
- **Pédales et volant :** gaz, frein (part électrique en bleu, disques en rouge, d'après les couples mesurés par la voiture) et angle du volant, en direct et en courbes.
- **Compteur :** état de la connexion et tous les capteurs avec min et max.
- **Trajets :** statistiques sans les arrêts, part électrique, chronos, historique, courbes et export CSV.
- **Moteur :** suivi E85, consommation, batterie 12 V.
- **Batterie :** 14 blocs, températures, ventilateur (simulé pour l'instant).
- **Plus :** connexion, codes défaut en français, journal des pleins, terminal de lecture, réglages.

## Construire l'APK

Chaque envoi sur `main` lance GitHub Actions, qui exécute les tests, construit l'APK et le publie dans Releases. Pour le lancer à la main : onglet **Actions > Construire l'APK > Run workflow**. La branche `dev` compile sans publier et range les captures d'écran sur la branche `captures`.

Pour garder la même signature d'une version à l'autre, ajoute les secrets `KEYSTORE_BASE64` et `SIGNING_PASSWORD` (alias de clé : `prius`).

## Organisation

- `core` : protocole ELM327, ISO-TP, PID, lecture en continu, trajets, E85, G, simulateur et dessin du compteur. Kotlin pur, testé.
- `app` : Bluetooth, service, stockage et écrans (Jetpack Compose). Un test ouvre chaque écran.
- `core/src/main/resources/prius2.json` : PID propriétaires Prius 2. `validated: false` signifie « à vérifier sur la voiture ».
- `tools/preview` : génère les images de `docs/captures` avec le même code que l'app.

## Sécurité

- Seules les lectures connues partent vers la voiture (`CommandGuard`). Unique exception : l'effacement des codes défaut, à l'arrêt, moteur éteint, après double confirmation.
- Le diagnostic et le terminal sont bloqués quand la voiture roule.
- Projet personnel, sans lien avec Toyota ni Vgate.

Police Saira : licence SIL Open Font License, texte dans `app/src/main/assets/saira-OFL.txt`.
