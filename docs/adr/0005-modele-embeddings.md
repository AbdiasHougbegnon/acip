# ADR 0005 — Modèle d'embeddings : embeddinggemma

- Statut : accepté
- Date : 2026-12-16

## Contexte

Le RAG (étape I5) a besoin d'un modèle d'embeddings local, rapide sur CPU et correct en français. Deux candidats ont
été mesurés par `acip-bench` sur la machine cible (Intel i7-8665U, 16 Go, sans GPU) : retrouver, parmi quatre
passages de profil en français, celui qui correspond à « Développement d'API REST avec Spring Boot ».

## Mesures

| Modèle | Taille | Dimensions | Contexte | Temps (5 textes) | Débit | Bon passage en 1er | Écart avec le 2e |
| --- | --- | --- | --- | --- | --- | --- | --- |
| embeddinggemma | 621 Mo | 768 | 2 048 | 0,3 s | 302 tok/s | oui | 0,410 |
| qwen3-embedding:0.6b | 639 Mo | 1 024 | 32 768 | 1,1 s | 85 tok/s | oui | 0,364 |

## Décision

`embeddinggemma`, route `embeddings` (migration V3). Les passages du RAG font 150 à 300 mots : le contexte de 2 048
tokens suffit.

## Conséquences

Chaque vecteur enregistre le nom et l'empreinte du modèle ; changer de modèle créera une nouvelle version d'index
(dossier de conception, §9). Le test est petit (4 passages) : il sera refait sur le vrai profil à l'étape I5.
