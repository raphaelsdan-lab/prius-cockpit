# Prius Cockpit

Tableau de bord Android gratuit et hors ligne pour la Toyota Prius 2 (2005), pensé pour un adaptateur Vgate iCar Pro BLE 4.0 et un mélange E85 / SP95-E10.

![Compteur en mode thermique](docs/captures/cockpit-thermique.png)

**État : version 0.2, mode démo.** Toutes les valeurs sont simulées et l'app ne se connecte pas encore à la voiture.

## Installer l'app

1. Sur le téléphone, ouvre la [dernière version](https://github.com/raphaelsdan-lab/prius-cockpit/releases/latest).
2. Télécharge `prius-cockpit.apk`, puis ouvre-le.
3. Android demande d'autoriser l'installation depuis ton navigateur : accepte, puis reviens en arrière.

Si une mise à jour est refusée pour « conflit de signature », désinstalle l'ancienne version d'abord. Cela efface les données de l'app.

## Contenu de la démo

- **Paysage :** compteur plein écran. Touche l'écran pour afficher les boutons (menus, blocage, nuit, HUD).
- **Portrait :** Compteur, Trajet, Moteur, Batterie et Réglages.
- **Réglages > Simuler une surchauffe :** déclenche l'alerte à l'écran et à la voix.

## Construire l'APK

Chaque envoi sur `main` lance GitHub Actions, qui exécute les tests, construit l'APK et le publie dans Releases. Pour le lancer à la main : onglet **Actions > Construire l'APK > Run workflow**.

Pour garder la même signature d'une version à l'autre, ajoute les secrets `KEYSTORE_BASE64` et `SIGNING_PASSWORD` (alias de clé : `prius`).

## Organisation

- `core` : protocole ELM327, ISO-TP, PID, calculs de trajet, analyse E85, simulateur et dessin du compteur. Kotlin pur, testé.
- `app` : écrans Android (Jetpack Compose).
- `core/src/main/resources/prius2.json` : PID propriétaires Prius 2. `validated: false` signifie « à vérifier sur la voiture ».
- `tools/preview` : génère les images de `docs/captures` avec le même code que l'app.

## Sécurité

- Le filtre de commandes (`CommandGuard`) n'accepte que les lectures connues.
- Ne manipule pas l'app en conduisant.
- Projet personnel, sans lien avec Toyota ni Vgate.

Police Saira : licence SIL Open Font License, texte dans `app/src/main/assets/saira-OFL.txt`.
