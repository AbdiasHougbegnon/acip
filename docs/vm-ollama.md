# Faire tourner les modèles sur une VM distante

Seul Ollama part sur la VM. La base de données, le backend, le worker, l'interface et tous les fichiers personnels
restent sur le PC. Le worker parle à Ollama par un tunnel SSH chiffré : vu du PC, Ollama reste à `127.0.0.1:11434`,
et il n'est jamais exposé sur le réseau.

Avant tout envoi au modèle, le worker masque l'identité (e-mail, téléphone, liens, adresse, nom connu) ; seul le
parcours et le texte des offres transitent par la VM, le temps d'un calcul.

## 1. Vérifier la VM

```bash
uname -a                 # système (Linux attendu)
nproc; free -g           # cœurs et mémoire
nvidia-smi               # carte graphique NVIDIA et mémoire vidéo (si présente)
df -h ~                  # place disque : prévoir 15 Go pour les modèles
```

## 2. Installer Ollama sur la VM

```bash
curl -fsSL https://ollama.com/install.sh | sh     # ou suivre https://ollama.com/download/linux
ollama --version
```

Ollama doit écouter **uniquement en local** sur la VM (c'est le réglage par défaut : `127.0.0.1:11434`). Ne pas
définir `OLLAMA_HOST=0.0.0.0` : le tunnel SSH suffit.

Sans droits administrateur, l'archive autonome fonctionne aussi (voir la page de téléchargement) :
`ollama serve &` lance le serveur dans la session.

## 3. Télécharger les modèles

```bash
ollama pull qwen3.5:4b       # analyse d'offre, plan, rédaction et optimisation du CV
ollama pull qwen3.5          # extraction du profil (9B)
ollama pull embeddinggemma   # comparaison par le sens et tests ATS
ollama pull llama3.2         # classification
```

Avec une carte graphique d'au moins 12 Go de mémoire vidéo, on peut passer la rédaction sur le 9B (meilleur titre,
rédaction plus fidèle) : il suffit de changer la route `redaction_cv` dans les réglages.

## 4. Ouvrir le tunnel depuis le PC

Arrêter d'abord l'Ollama du PC (icône près de l'horloge → Quit), puisque le tunnel utilise le même port :

```powershell
ssh -N -L 11434:127.0.0.1:11434 utilisateur@adresse-de-la-vm
```

La fenêtre reste ouverte tant que le tunnel sert. Vérifier depuis une autre fenêtre :

```powershell
Invoke-RestMethod http://127.0.0.1:11434/api/tags   # doit lister les modèles de la VM
```

### Tunnel automatique

Avec une clé SSH autorisée sur la VM, ACIP ouvre le tunnel lui-même et le rouvre après une coupure (VPN, veille du
PC). Dans `.env`, choisir un port libre pour ne pas gêner l'Ollama du PC :

```
OLLAMA_URL=http://127.0.0.1:21434
OLLAMA_SSH_TARGET=utilisateur@adresse-de-la-vm
OLLAMA_SSH_KEY=%USERPROFILE%/.ssh/id_ed25519_acip
```

`scripts\start-acip.ps1` lance alors `scripts\tunnel-vm.ps1` en arrière-plan ; on peut aussi le lancer seul. Son
journal est `data\logs\tunnel.log`. Si la VM n'est joignable que par un VPN, c'est à l'utilisateur de le connecter.

Si le tunnel est refusé (« administratively prohibited »), le serveur SSH de la VM contient `AllowTcpForwarding no` :
c'est à son administrateur de décider de l'autoriser.

## 5. Dire au worker que le modèle est distant

Dans `.env` à la racine du dépôt, indiquer la mémoire dont Ollama dispose sur la VM (mémoire vidéo s'il y a une
carte graphique, sinon RAM), en Go :

```
OLLAMA_REMOTE_MEMORY_GB=16
```

Le garde-fou mémoire compare alors cette capacité aux modèles chargés sur la VM, et non plus à la RAM du PC.
Supprimer la ligne pour revenir à l'Ollama local.

## 6. Mesurer

```powershell
cd ai-engine; uv run acip-bench --roles analyse_offre redaction_cv --post
```

Les mesures apparaissent dans les réglages des modèles et permettent de comparer avec le portable.
