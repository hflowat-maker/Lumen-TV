# Lumen TV

Lecteur Xtream Codes pour Android TV / Google TV, pensé pour la télécommande : interface façon Netflix, démarrage instantané, lecteur robuste.

## Fonctionnalités

- **TV en direct** avec guide des programmes (en cours, à suivre), zapping haut/bas, saisie du numéro de chaîne, liste des chaînes dans le lecteur
- **Films et séries** : affiches, fiches détaillées, saisons et épisodes, bande-annonce YouTube
- **Continuer à regarder** : reprise exacte, épisode suivant automatique
- **Profils** (jusqu'à 8) avec profil enfant, code PIN et code parental
- **Recherche globale** sur chaînes, films et séries avec clavier à l'écran
- **Ma liste** : appui long sur OK pour ajouter un film, une série ou une chaîne
- **Lecteur Media3** : reconnexion automatique, pistes audio et sous-titres, décodage logiciel AC3 / E-AC3 / DTS, format d'image

## Installation sur Google TV

1. Sur la TV : *Paramètres → Système → À propos → Build Android TV OS*, appuyez 7 fois pour activer le mode développeur.
2. Installez l'application **Downloader** (AFTVnews) depuis le Play Store.
3. *Paramètres → Applications → Sécurité et restrictions → Sources inconnues* : autorisez Downloader.
4. Dans Downloader, saisissez l'adresse de la dernière version :
   `https://github.com/<compte>/<dépôt>/releases/latest/download/lumen-tv.apk`

Chaque modification poussée sur `main` recompile l'APK automatiquement (onglet *Actions*). Les mises à jour s'installent par-dessus la version précédente sans perdre vos données.

## Forja TV

Le dépôt compile aussi **Forja TV** (module `forja/`) : le catalogue de [forja.ma](https://forja.ma) (SNRT : séries, films, théâtre, documentaires marocains, gratuits) dans une interface native façon Lumen TV.

- **Accueil** : Continuer à regarder, À la une, Les plus regardés, puis chaque rubrique ; onglets Séries, Films, Théâtre, Documentaires, Divertissement (une étagère par genre) et Ma liste
- **Fiche** : résumé, distribution, saisons et épisodes, reprise là où on s'était arrêté, titres similaires
- **Recherche** avec clavier à l'écran, **Tout voir** par rubrique
- **Appui long sur OK** sur une affiche : ajouter ou retirer de Ma liste
- **Lecture** dans le lecteur officiel de Forja (Forja refuse la lecture de ses vidéos ailleurs), en plein écran et publicités comprises : OK pause, ← / → 15 s, Retour pour revenir ; **↑ / ↓ : sélection des boutons du lecteur aux flèches** (cadre doré, OK pour appuyer, Retour pour revenir à la vidéo) ; OK accepte le bandeau cookies quand Forja l'affiche ; appui long sur OK : pointeur de secours ; reprise et épisode suivant automatiques

Installation avec Downloader, comme Lumen TV :
`https://github.com/hflowat-maker/Lumen-TV/releases/latest/download/forja-tv.apk`

## Salon (télécommande iPhone)

Le dépôt compile aussi **Salon** (module `salon/`) : une petite appli pour la TV qui transforme l'iPhone en télécommande, sans rien installer sur l'iPhone.

- Sur la TV, Salon tourne en permanence (il démarre avec la TV) et sert une page de télécommande sur **http://salon.local:8765** ; l'écran de l'appli affiche aussi un QR code et l'adresse IP directe.
- Les commandes passent par le service de télécommande officiel de Google TV (celui de l'appli Google TV) : elles fonctionnent dans toutes les applis.
- **Pavé** : glisser pour se déplacer, toucher une flèche ou OK, maintenir une flèche pour répéter, maintenir OK pour l'appui long (Ma liste dans Lumen) ; **Retour, Accueil, Lecture/Pause, volume, muet, veille** ; **Clavier** (tape du texte dans le champ ouvert sur la TV ; s'ouvre tout seul quand la TV demande une saisie) ; **Applis** (ouvre n'importe quelle appli de la TV).
- Première fois : touche « Afficher le code sur la télé » sur l'iPhone et tape le code à 6 caractères qui apparaît sur la TV.
- Dans Safari : Partager → « Sur l'écran d'accueil » pour l'avoir comme une appli.

Installation avec Downloader :
`https://github.com/hflowat-maker/Lumen-TV/releases/latest/download/salon.apk`

Puis ouvrir Salon une fois sur la TV.

## Compilation locale

```
./gradlew assembleRelease
```

Les APK se trouvent dans `app/build/outputs/apk/release/` (Lumen TV), `forja/build/outputs/apk/release/` (Forja TV) et `salon/build/outputs/apk/release/` (Salon).
