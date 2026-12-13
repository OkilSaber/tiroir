<p align="center">
  <img src=".github/assets/banner.svg" alt="Tiroir : partage un post X ou Instagram, ses médias atterrissent dans l'app" width="100%">
</p>

<p align="center">
  <a href="https://github.com/OkilSaber/tiroir/releases/latest"><img alt="Dernière version" src="https://img.shields.io/github/v/release/OkilSaber/tiroir?style=flat-square&color=FF1E2D&labelColor=000000&label=version"></a>
  <img alt="Android 8+" src="https://img.shields.io/badge/android-8.0%2B-FF1E2D?style=flat-square&labelColor=000000&logo=android&logoColor=white">
  <img alt="Kotlin" src="https://img.shields.io/badge/kotlin-2.4-FF1E2D?style=flat-square&labelColor=000000&logo=kotlin&logoColor=white">
  <img alt="Jetpack Compose" src="https://img.shields.io/badge/jetpack-compose-FF1E2D?style=flat-square&labelColor=000000&logo=jetpackcompose&logoColor=white">
</p>

<p align="center">
  <b>Dans X ou Instagram, tu fais « Partager → Tiroir ». Tu ne quittes pas l'app.<br>
  Vidéos, photos, GIF, reels, carrousels, Spaces et lives se téléchargent en arrière-plan.</b>
</p>

---

## ▸ Ce que fait Tiroir

|  |  |
|---|---|
| **⇣ Partage et c'est parti** | L'écran de partage se ferme aussitôt : un toast « Téléchargement lancé », et tu restes dans X ou Instagram. |
| **▶ X** | Vidéos (meilleure qualité dispo), photos en taille originale, GIF, **Spaces** (audio) et **rediffusions de lives vidéo**. |
| **◎ Instagram** | **Reels**, vidéos, photos et **carrousels** (un fichier par élément) des posts publics, sans compte. |
| **❚❚ Pause et reprise** | Pause, reprise ou annulation depuis la notification ou depuis l'app. Si l'app est tuée en plein téléchargement, il reprend où il en était : à l'octet près pour les fichiers, au dernier morceau complet pour les Spaces et lives. |
| **≋ Débit maîtrisé** | Nombre de téléchargements simultanés (1 à 5) et vitesse max réglables. |
| **≠ Pas de doublons** | Un post déjà dans la bibliothèque ou déjà en cours n'est pas retéléchargé, même partagé sous un autre lien. |
| **▤ Bibliothèque** | Grille de tout ce qui a été téléchargé, filtres `vid · img · space · gif`, sélection multiple pour supprimer d'un coup. |
| **⛶ Lecteur intégré** | Plein écran, double tap à gauche / au centre / à droite pour -10 s / pause / +10 s, swipe d'un média au suivant, scrub réactif. |
| **▁▃▆ Visualiseur audio** | Pour les Spaces : des barres en temps réel, calculées sur le son réellement joué, sans permission micro. |
| **◐ Thèmes** | Six thèmes prédéfinis, couleurs de fond et d'accent libres, thèmes perso enregistrables. |
| **⧉ Tuile réglages rapides** | Télécharge le lien copié en un tap depuis le volet, pratique quand une app ne propose pas Tiroir dans son menu Partager. |
| **⌂ Ton dossier** | Par défaut `Téléchargements/Tiroir`, ou n'importe quel dossier de ton choix. |

<p align="center">
  <img src=".github/assets/themes.svg" alt="Les six thèmes : Ambre, Bloodmoon, Phosphore, Glacier, Synthwave, Papier" width="100%">
</p>

## ▸ Installer

1. Télécharge **`tiroir-x.y.z.apk`** depuis la [dernière release](https://github.com/OkilSaber/tiroir/releases/latest).
2. Ouvre-le sur ton téléphone et autorise l'installation d'apps de cette source si Android le demande.
3. Ouvre Tiroir une fois pour autoriser les notifications.

Ensuite, dans X ou Instagram : **Partager → Tiroir**.

> **Instagram ne propose pas toujours Tiroir dans son menu Partager.** Ajoute la tuile **Tiroir** aux réglages rapides (`[cfg]` → `[ ajouter la tuile ]`), puis : **Copier le lien** dans Instagram → tire le volet → touche **Tiroir**. Le téléchargement part sans quitter l'app. Tu peux aussi coller un lien avec le bouton `[ coller un lien ]`.

> Liens reconnus :
> - **X** : `x.com/…/status/…`, `twitter.com/…`, `t.co/…`, `x.com/i/spaces/…`, `x.com/i/broadcasts/…`, `periscope.tv/w/…`
> - **Instagram** : `instagram.com/p/…`, `/reel/…`, `/reels/…`, `/tv/…`, `/share/…`, `instagr.am/…`

## ▸ Comment ça marche

```
 X / IG ─partage─▶ ShareReceiverActivity ──▶ DownloadService ──▶ fichier partiel ──▶ ton dossier
               (invisible, se ferme      (premier plan,       (stockage privé,     (SAF ou
                tout de suite)            file + pool)         reprise possible)    MediaStore)
```

- **Posts** : API d'intégration publique de X (`cdn.syndication.twimg.com`), avec repli GraphQL et jeton invité.
- **Instagram** : données du post intégrées à sa page publique, puis page d'intégration (`/embed/captioned/`) en repli, puis GraphQL web. Sans compte.
- **Spaces et lives** : jeton invité → métadonnées (`AudioSpaceById`, `BroadcastQuery`) → `live_video_stream/status` → playlist HLS. Les segments sont téléchargés puis recollés (`.aac` pour les Spaces audio, `.ts` pour la vidéo).
- **Reprise** : les tâches sont enregistrées dans `jobs.json`. Pour un fichier simple, la reprise passe par `Range` + `If-Range`. Pour du HLS, elle repart du dernier segment complet. Si un lien a expiré, le post est relu pour en obtenir un nouveau.

> X et Instagram changent régulièrement leurs API internes. Les valeurs qui peuvent casser sont regroupées en tête de [`TwitterExtractor.kt`](app/src/main/java/app/tiroir/extract/TwitterExtractor.kt) (`object XApi`) et de [`InstagramExtractor.kt`](app/src/main/java/app/tiroir/extract/InstagramExtractor.kt) (`object IgApi`).

## ▸ Compiler

Prérequis : Android SDK (compileSdk 36) et un JDK 17 à 25. Le JDK embarqué d'Android Studio convient.

```bash
./gradlew assembleDebug
```

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

| Stack | |
|---|---|
| Langage | Kotlin 2.4, coroutines |
| UI | Jetpack Compose, Material 3, JetBrains Mono |
| Lecture | Media3 / ExoPlayer (HLS, AudioProcessor maison pour le spectre) |
| Réseau | OkHttp |
| Images | Coil 3 |

<details>
<summary><b>Arborescence</b></summary>

```
app/src/main/java/app/tiroir/
├── extract/    TwitterExtractor (posts, Spaces, lives), InstagramExtractor, routeur, HlsDownloader
├── download/   DownloadService, MediaDownloader, JobStore, notifications, limiteur de débit
├── storage/    écriture vers SAF / MediaStore
├── data/       historique de la bibliothèque
├── settings/   réglages de téléchargement
└── ui/         bibliothèque, lecteur, visualiseur, réglages, thèmes
```
</details>

## ▸ Limites connues

- Un live **encore en cours** n'est pas téléchargé : il faut attendre la fin, et que l'auteur ait activé la rediffusion.
- Les longues rediffusions pèsent lourd : environ 1 Go par heure en 720p60, toujours dans la meilleure qualité.
- Les posts protégés ou réservés aux comptes connectés ne sont pas accessibles : Tiroir n'utilise aucun compte.
- **Instagram** : sans compte, les vidéos avec son plafonnent souvent à 720p (le 1080p n'existe qu'avec la piste audio séparée). Trop de posts d'affilée et Instagram bloque quelques minutes. Stories, highlights et comptes privés ne sont pas pris en charge.

## ▸ Avertissement

Projet personnel, sans lien avec X Corp. ni Meta. Ne télécharge que des contenus que tu as le droit de conserver, et respecte les droits de leurs auteurs.
