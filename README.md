<div align="center">

<img src="assets/logo.png" alt="SkyHand" width="140">

# SHBiomeColors

*Biomes aux couleurs personnalisées (herbe, feuillage, eau, ciel, brouillards), posés sur une sélection WorldEdit*

<img src="https://img.shields.io/badge/Paper-26.3-f2a900?style=for-the-badge" alt="Paper 26.3"> <img src="https://img.shields.io/badge/Java-25-e76f00?style=for-the-badge" alt="Java 25"> <img src="https://img.shields.io/badge/SkyHand-Opale-3aa655?style=for-the-badge" alt="SkyHand Opale">

</div>

---

## Présentation

Le staff sélectionne une zone avec WorldEdit et lui donne une couleur d'herbe, de feuillage, d'eau, de ciel, de brouillard ou de brouillard sous l'eau. Le plugin crée pour cela un biome personnalisé qui reprend toutes les propriétés du biome d'origine (température, pluie ou neige, sons, particules, musique, mobs) et ne change que les couleurs demandées. Les joueurs Java voient ces couleurs sans pack de ressources ; les joueurs Bedrock ne les voient pas.

Utilisé sur : **Opale**.

## Fonctionnement

**Datapack.** Chaque biome est dans `biomes.yml` (identifiant, nom, biome d'origine, six couleurs) et sa définition complète dans le datapack `datapack/`, écrit avant le chargement des mondes et lu par le serveur à son démarrage. Un biome nouveau ou recoloré n'apparaît donc qu'après un redémarrage.

**Rien ne se perd.** Le datapack ne fait que grandir : un biome retiré de `biomes.yml` à la main y est repris depuis le datapack, et seul `/shbiomecolors remove` en sort un biome, après un scan qui ne l'a trouvé dans aucun chunk. Chaque fichier est écrit dans un fichier temporaire puis renommé, et seulement si son contenu change ; une écriture qui échoue est signalée et ne change rien.

**Mise à jour de Minecraft.** Le format du datapack suit la version du serveur. Avant le chargement des mondes, le plugin vérifie que chaque biome est bien chargé ; s'il en manque un, le serveur s'arrête avec un message clair (`demarrage.arret-si-biome-manquant`), au lieu de charger des chunks qui deviendraient des plaines. Un datapack invalide arrête aussi le serveur avant les mondes (contrôle du jeu).

**Pose d'une zone.** La pose est étalée sur plusieurs ticks, chunk par chunk, avec des chunks chargés sans bloquer. Seules les cellules qui changent sont posées, et le joueur ne reçoit que les biomes de chaque chunk (comme avec `/fillbiome`), pas le chunk entier. Celui qui a lancé la pose en suit l'avancement. Une zone dont le biome n'est pas encore chargé attend dans `en-attente.yml` et elle est posée au démarrage suivant ; une pose interrompue par un arrêt reprend au démarrage.

**Cubes de 4 blocs.** Le jeu range les biomes par cubes de 4×4×4 blocs : une couleur peut déborder jusqu'à 3 blocs autour de la sélection.

**Scan.** `/shbiomecolors scan` lit les fichiers de région de chaque monde hors du fil principal, en priorité basse et avec un débit plafonné, puis relit les chunks chargés en mémoire. Il donne pour chaque biome le nombre de chunks qui l'utilisent, par monde, avec quelques positions.

## Mode réseau

Pour plusieurs serveurs de jeu qui partagent les mêmes îles (chaque île a un seul serveur hôte). La section `reseau` de `config.yml` le règle ; `reseau.actif: false` le coupe entièrement.

**Biomes partagés (avec SHNetwork).** Un biome créé ou recoloré est publié sur le canal `shbiomecolors`. Les autres serveurs l'ajoutent à leur `biomes.yml` et à leur datapack, sans toucher à aucune zone et sans le republier. Chaque serveur annonce ses biomes quelques secondes après son démarrage : ceux qui tournent lui envoient les biomes qui lui manquent. Un biome présent partout mais avec d'autres couleurs n'est jamais écrasé, il est signalé dans les logs.

**Hôte des îles (avec SHSkyBridge et SuperiorSkyblock2).** Une sélection dans une île hébergée par un autre serveur, ou à cheval sur plusieurs hôtes, est refusée. Une zone en attente n'est posée que si son île est hébergée ici ; sinon elle reste dans `en-attente.yml` et elle est revue toutes les `reseau.relecture-zones` secondes.

Sans SHNetwork ni SHSkyBridge, le plugin fonctionne comme sur un serveur seul.

## Dépendances

- Optionnelles : `WorldEdit` ou `FastAsyncWorldEdit` (sélection), `SHNetwork`, `SHSkyBridge` et `SuperiorSkyblock2` (mode réseau)

## Commandes

| Commande | Alias | Description | Permission |
|---|---|---|---|
| `/shbiomecolors set <grass\|foliage\|water\|waterfog\|sky\|fog> <#rrggbb\|default> [biome]` | — | Joueur : la sélection reçoit le biome (nouveau biome tiré du centre de la sélection sans `[biome]`). Console : recolore le biome donné. | `shbiomecolors.admin.set` |
| `/shbiomecolors get` | — | Biome et couleurs à sa position | `shbiomecolors.admin.get` |
| `/shbiomecolors list` | — | Biomes personnalisés | `shbiomecolors.admin.list` |
| `/shbiomecolors info <biome>` | — | Couleurs, nom, biome d'origine, état, zones en attente et dernier scan | `shbiomecolors.admin.info` |
| `/shbiomecolors pending` | — | Zones en attente et pose en cours | `shbiomecolors.admin.pending` |
| `/shbiomecolors name <biome> <nom>` | — | Nom lisible (l'identifiant ne change jamais) | `shbiomecolors.admin.name` |
| `/shbiomecolors scan` | — | Chunks qui utilisent chaque biome | `shbiomecolors.admin.scan` |
| `/shbiomecolors remove <biome>` | — | Retire un biome que le dernier scan n'a trouvé nulle part | `shbiomecolors.admin.remove` |
| `/shbiomecolors reload` | — | Relit `config.yml`, `messages.yml`, `biomes.yml` et `en-attente.yml` | `shbiomecolors.admin.reload` |

Un biome se désigne par son identifiant (`cbc:lagon` ou `lagon`) ou par son nom. `/shbiomecolors` sans argument affiche les sous-commandes que l'on peut utiliser.

## Permissions

| Permission | Description | Par défaut |
|---|---|---|
| `shbiomecolors.admin` | Toutes les commandes SHBiomeColors | `op` |
| `shbiomecolors.admin.set` | `/shbiomecolors set` | `op` |
| `shbiomecolors.admin.get` | `/shbiomecolors get` | `op` |
| `shbiomecolors.admin.list` | `/shbiomecolors list` | `op` |
| `shbiomecolors.admin.info` | `/shbiomecolors info` | `op` |
| `shbiomecolors.admin.pending` | `/shbiomecolors pending` | `op` |
| `shbiomecolors.admin.name` | `/shbiomecolors name` | `op` |
| `shbiomecolors.admin.scan` | `/shbiomecolors scan` | `op` |
| `shbiomecolors.admin.remove` | `/shbiomecolors remove` | `op` |
| `shbiomecolors.admin.reload` | `/shbiomecolors reload` | `op` |

## Configuration

Fichiers par défaut, avec des valeurs d'exemple. Cliquez sur un fichier pour l'ouvrir :

<pre>
plugins/SHBiomeColors/
├── <a href="src/main/resources/config.yml">config.yml</a>
└── <a href="src/main/resources/messages.yml">messages.yml</a>
</pre>

Écrits par le plugin : `biomes.yml` (modifiable à la main, effet au prochain redémarrage), `en-attente.yml` et `datapack/` (à ne pas modifier à la main).

## Compilation

Java 25 et Maven :

```bash
mvn clean package
```

Le jar est généré dans `target/`.

---

<div align="center">

<sub>Développé par <b>Cry_Legende</b> pour le serveur <b>SkyHand</b> · Tous droits réservés</sub>

</div>
