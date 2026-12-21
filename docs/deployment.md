# Déploiement Aquagenda

Une application Play `com.maximerollin.aquagenda`, un projet RevenueCat, un Supabase, un PostHog et un LogSnag. Ajouter un projet Firebase/Crashlytics si les rapports techniques doivent être activés. Les pistes internal, alpha et production partagent ces ressources ; `release_channel` permet de filtrer les analyses. Debug et Firebase Test Lab désactivent PostHog et Crashlytics. Debug désactive aussi les notifications d’avis LogSnag.

## Contrôles avant déploiement

`.github/workflows/verify-and-publish.yml` lance sur PR, main et integration : tests JVM, unités Android debug/release, lint, assemblage release, garde-fous de configuration, tests Edge, migrations et tests SQL/RLS, intégration HTTP authentifiée et instrumentation sur un émulateur Pixel 6 API 36 (1080×2400, 420 dpi, proche du Pixel 9a). Les outils Android préinstallés sur le runner ne connaissent ni `pixel_9a` ni `pixel_9` ; Pixel_9a API 36 reste l’appareil de qualification locale. Les tests instrumentés passent par Android Test Orchestrator : un processus par test, sans effacer les données de l’app. Le backend CI a un projet et des ports dédiés ; il ne réinitialise pas la stack historique #10.

La publication est manuelle (`workflow_dispatch`) et dépend de la réussite de ces contrôles. Pistes disponibles : internal, alpha, production. Production exige main et la confirmation explicite, et prépare un **brouillon** Play. Configurer dans GitHub les environments `google-play-test` et `google-play-production`, avec approbation humaine obligatoire sur le second. Ces protections doivent être réglées dans GitHub ; le fichier workflow ne les crée pas. `workflow_dispatch` n’est proposé qu’une fois ce workflow présent sur la branche par défaut `main`.

**Ordre de déploiement — appliquer les migrations backend avant de publier l’app.** Avant tout `workflow_dispatch` de publication, appliquer sur le Supabase de production toutes les migrations versionnées de `supabase/migrations/` (`supabase db push`), en particulier `20261104100000_aquarium_photos.sql` (lot 4 : bucket `aquarium-photos`, colonne `photo_id`) et `20261105100000_inhabitants.sql` (lot 5 : table `inhabitants`). L’app lit `inhabitants` à chaque synchronisation : publiée avant la migration, chaque pull échoue et toute la synchronisation s’arrête. Vérifier dans le tableau de bord Supabase que la table `inhabitants` existe avant de lancer la publication. Même règle pour `20261124100000_tasks.sql` (tables `tasks` et `task_occurrences`, lues elles aussi à chaque synchronisation depuis que les Tâches sont synchronisées) : vérifier que les deux tables existent. Même règle pour `20261215100000_aquarium_members.sql` (Aquariums partagés, #99) : l’app lit les Aquariums avec `select=*,pro_covered` et les autres tables avec leur colonne `created_by`. Publiée avant la migration, chaque pull échoue. Vérifier que la fonction `pro_covered` et la table `aquarium_members` existent. Pour les invitations (#100), appliquer aussi `20261217100000_aquarium_invitations.sql` : sans elle, partager, rejoindre et quitter un Aquarium échouent, mais la synchronisation continue. Pour la récupération d'un Aquarium partagé (#103), appliquer `20261218100000_aquarium_recovery.sql` avant de publier l'app qui la propose : sans elle, supprimer le compte du propriétaire efface encore l'Aquarium de ses Membres. La migration ne change rien pour une app déjà installée : les colonnes lues restent les mêmes, et `awaiting_recovery_since` s'ajoute aux Aquariums. Elle ajoute aussi un déclencheur sur `auth.users` : un compte supprimé depuis le tableau de bord Supabase passe par le même nettoyage que la suppression dans l'app. Pour « qui a fait quoi » (#101), appliquer `20261218120000_task_occurrence_resolver.sql` avant de publier l'app qui lit `resolved_by` : sans elle, la synchronisation continue, mais chaque Tâche faite dans un Aquarium partagé est attribuée à « Ancien participant ». Une app déjà installée ne lit pas la colonne, et ses Occurrences résolues la remplissent quand même. Pour les notifications d'activité (#102), appliquer `20261218140000_activity_notifications.sql` et déployer `send-activity-notifications` (voir « Notifications d'activité ») : la migration ne change rien pour une app déjà installée, qui n'enregistre simplement pas de téléphone.

**Avis et commentaires — déployer la migration et la fonction avant l’app.** Avant de publier une app qui envoie les nouveaux champs (type, espèce, version, langue, identifiant d’installation), appliquer la migration `20261110100000_product_feedback_context.sql` (`supabase db push`), puis déployer la fonction Edge `submit-feedback` (`supabase functions deploy submit-feedback --no-verify-jwt`, explicite, sans se reposer sur `config.toml` seul). La fonction vérifie elle-même le jeton Bearer (`401` s’il est invalide) et accepte sans jeton un retour anonyme portant un identifiant d’installation.

Contrôle après déploiement (`$URL` = `https://<projet>.supabase.co/functions/v1/submit-feedback`) :

```bash
# Corps vide, sans authentification : 400
curl -s -o /dev/null -w '%{http_code}\n' -X POST "$URL" -H 'Content-Type: application/json' -d '{}'
# Retour anonyme valide : 204 (puis supprimer la ligne en SQL : delete from product_feedback where message = 'smoke test';)
curl -s -o /dev/null -w '%{http_code}\n' -X POST "$URL" -H 'Content-Type: application/json' \
  -d "{\"message\":\"smoke test\",\"installId\":\"$(uuidgen | tr A-Z a-z)\"}"
# Jeton invalide + corps valide : 401
curl -s -o /dev/null -w '%{http_code}\n' -X POST "$URL" -H 'Content-Type: application/json' -H 'Authorization: Bearer garbage' \
  -d "{\"message\":\"smoke test\",\"installId\":\"$(uuidgen | tr A-Z a-z)\"}"
```

Attendu : `400`, `204`, `401`. Supprimer la ligne `smoke test` créée par le deuxième appel avant de poursuivre.

Protections attendues :

- `google-play-test` : branches de déploiement limitées à `main` et `integration/aqualog-v1` ;
- `google-play-production` : branche `main` seule, relecteur obligatoire, auto-approbation interdite ;
- `main` et `integration/aqualog-v1` : PR et check « JVM, Android, backend and configuration checks » obligatoires, force-push et suppression interdits.

Les actions du workflow sont épinglées par SHA de commit, car le job de publication manipule la clé d’upload et le compte de service Play.

## Configuration GitHub

Tous les secrets ci-dessous sont des secrets d’**environment** (présents dans les deux environments), jamais des secrets de dépôt : seul le job de publication, après les contrôles et sur une branche autorisée, peut les lire.

Secrets de signature/distribution : `KEYSTORE` (base64 de la clé d’upload), `SIGNING_KEY_ALIAS`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_PASSWORD`, `PLAY_STORE_SERVICE_ACCOUNT_JSON` (compte de service dédié à la publication, distinct de celui de RevenueCat).

Configuration publique de l’app transmise comme secrets GitHub :

- `AQUALOG_SUPABASE_URL`, `AQUALOG_SUPABASE_ANON_KEY` ;
- `AQUALOG_REVENUECAT_PUBLIC_API_KEY` (`goog_…`) ;
- `AQUALOG_POSTHOG_API_KEY`, `AQUALOG_POSTHOG_HOST` ;
- `AQUALOG_FIREBASE_APPLICATION_ID`, `AQUALOG_FIREBASE_API_KEY`, `AQUALOG_FIREBASE_PROJECT_ID` ;
- `AQUALOG_PRIVACY_URL`, `AQUALOG_TERMS_URL` (pages hébergées, en `https://`) ;
- `AQUALOG_SUPPORT_EMAIL` (adresse e-mail d’assistance seule, sans `mailto:` ; remplace l’ancien `AQUALOG_SUPPORT_URL`, à supprimer des environments) ;
- `AQUALOG_LOGSNAG_PROJECT`, `AQUALOG_LOGSNAG_REVIEW_PUBLIC_TOKEN` (Public, limité à reviews) ;
- `AQUALOG_GOOGLE_WEB_CLIENT_ID` (facultatif : identifiant du client OAuth **Web** déjà renseigné dans le fournisseur Google de Supabase, `….apps.googleusercontent.com`, jamais son secret). Voir [Connexion Google native](#connexion-google-native).

Les groupes Supabase/PostHog/Firebase/LogSnag doivent être complets ou entièrement absents ; la publication exige Supabase, RevenueCat, les URLs de confidentialité et de conditions d’utilisation, et l’adresse d’assistance. Le workflow choisit `AQUALOG_DISTRIBUTION_TRACK`, `versionCode=GITHUB_RUN_NUMBER` et `versionName=AA.MMJJ.N` : année sur deux chiffres, mois puis jour à l'heure de Paris, et N le nombre de versions déjà publiées ce jour-là, à partir de 0 (par exemple `26.1202.0`, puis `26.1202.1`). Après un envoi réussi, le workflow pose le tag `v<versionName>` sur le commit construit ; N se déduit de ces tags, si bien qu'un envoi échoué ne consomme pas de numéro. `git checkout v26.1202.1` redonne le code exact d'une version signalée. Maintenir un versionCode supérieur à toute version déjà téléversée et conserver la même clé d’upload. Un premier téléversement manuel et les formalités Play Console peuvent être nécessaires avant l’accès API. Les secrets serveur RevenueCat/LogSnag et service_role restent exclusivement dans Supabase : voir [configuration des achats](revenuecat-setup.md).

Crashlytics : Firebase est configuré depuis `BuildConfig`, sans `google-services.json`, donc le plugin Gradle Crashlytics n’envoie pas `mapping.txt`. La release reçoit quand même son propre identifiant de mapping (sans lui, chaque build portait `000…0` et Crashlytics ne pouvait désobfusquer aucune trace), puis le workflow envoie `mapping.txt` avec `firebase crashlytics:mappingfile:upload`, avant le téléversement Play. Cet envoi n’utilise que `AQUALOG_FIREBASE_APPLICATION_ID` : aucun secret en plus.

Le debug porte le même package, mais sa signature diffère normalement de Play : il ne peut pas cohabiter avec l’app du store. Préserver les données via export avant un changement d’installation nécessitant une désinstallation ; aucune suppression automatique n’est prévue. Les anciens packages `.dev`/`.beta` ne sont pas migrés automatiquement.

## Connexion Google native

Avec `AQUALOG_GOOGLE_WEB_CLIENT_ID`, « Continuer avec Google » ouvre le panneau système de Credential Manager, qui affiche le nom de l'app et les comptes du téléphone, au lieu de la page web Google qui affiche le domaine du projet Supabase. Google remet un jeton d'identité ; l'app l'échange contre une session Supabase (`grant_type=id_token`, avec un nonce dont Google a signé le hachage SHA-256). Supabase reste l'autorité : même utilisateur, mêmes jetons, mêmes règles RLS. Sans la variable, ou si le panneau ne peut pas s'afficher (pas de services Google Play, signature non enregistrée…), l'app reprend la page web ; une annulation dans le panneau reste une annulation.

Configuration Google Cloud (projet « Aquagenda », Identifiants) :

1. Créer un client OAuth de type **Android** : package `com.maximerollin.aquagenda`, empreinte SHA-1 du **certificat de signature d'application** (Play Console → Intégrité de l'application → Signature d'application). Ce client n'a ni secret ni réglage côté app : Google l'utilise seulement pour reconnaître la signature.
2. Pour les builds téléversées par la clé d'upload avant re-signature (rare) ou pour tester une build debug locale, créer un client Android par empreinte supplémentaire (`keytool -list -v -keystore <clé>`).
3. Rien à changer dans Supabase : le jeton est émis pour le client Web, déjà déclaré dans le fournisseur Google.

## Liste de contrôle de publication

- Mettre à jour la politique de confidentialité hébergée (retours utilisateur avec ou sans compte, identifiant d’installation aléatoire, demande d’avis Google Play) avant la mise en ligne.
- Mettre à jour le formulaire « Sécurité des données » de la Play Console : contenu généré par l’utilisateur (retours envoyés au développeur) et identifiant aléatoire de l’appareil pour les retours sans compte.
- Retirer les photos d’aquarium de la politique hébergée et du formulaire « Sécurité des données » si elles y figurent : l’app n’en envoie plus. Celles déjà synchronisées restent dans le bucket `aquarium-photos` jusqu’à la remise à zéro de Supabase avant la production.

## Notifications d'activité (FCM)

Quand un participant enregistre une Session, termine une Tâche ou ajoute ou retire des habitants dans un Aquarium partagé, les autres participants reçoivent une notification. Quand un propriétaire supprime son compte, les Membres sont prévenus qu'ils peuvent récupérer l'Aquarium. Des déclencheurs enregistrent l'activité dans `activity_events`, puis pg_net appelle la fonction Edge `send-activity-notifications`. La fonction envoie un message de données par téléphone via Firebase Cloud Messaging, et le téléphone écrit la notification dans sa langue. Sans la configuration ci-dessous rien ne casse : l'activité attend, puis elle est abandonnée une heure plus tard sans être envoyée.

1. **Firebase** : utiliser le projet Firebase de Crashlytics. Dans la console Google Cloud de ce projet, activer « Firebase Cloud Messaging API » (V1, `fcm.googleapis.com`). Aucun secret GitHub en plus : l'app lit l'ID de l'expéditeur dans `AQUALOG_FIREBASE_APPLICATION_ID` (`1:<numéro>:android:<hash>`).
2. **Compte de service dédié** : dans Google Cloud, IAM et administration → Comptes de service → créer `aquagenda-fcm-sender` avec le seul rôle « Administrateur de l'API Firebase Cloud Messaging », puis Clés → Ajouter une clé → JSON. La clé du SDK Admin Firebase marcherait aussi, mais elle ouvre tout le projet. Puis `supabase secrets set --project-ref <ref> FCM_SERVICE_ACCOUNT="$(cat cle.json)"`, et supprimer le fichier. La clé ne va jamais dans l'app ni dans le dépôt.
3. **Secret partagé** entre la base et la fonction :
   ```bash
   SECRET=$(openssl rand -hex 32)
   supabase secrets set --project-ref <ref> AQUALOG_ACTIVITY_PUSH_SECRET="$SECRET"
   ```
   Puis, dans l'éditeur SQL du projet :
   ```sql
   select vault.create_secret('https://<ref>.supabase.co/functions/v1/send-activity-notifications', 'aqualog_activity_push_url');
   select vault.create_secret('<SECRET>', 'aqualog_activity_push_secret');
   ```
4. **Déployer** : `supabase db push`, puis `supabase functions deploy send-activity-notifications --no-verify-jwt`. La fonction vérifie elle-même le secret.
5. **Contrôler** avec `URL=https://<ref>.supabase.co/functions/v1/send-activity-notifications` :
   ```bash
   # Mauvais secret : 401
   curl -s -o /dev/null -w '%{http_code}\n' -X POST "$URL" -H 'Authorization: Bearer faux'
   # Bon secret : 200 et {"sent":0,"unregistered":0,"failed":0} s'il n'y a rien en attente
   curl -s -X POST "$URL" -H "Authorization: Bearer $SECRET"
   ```

Les jetons des téléphones (`device_push_tokens`) disparaissent à la déconnexion de l'app, à la suppression du compte, ou quand FCM répond que le jeton n'existe plus. Une activité de plus d'une semaine (un téléphone resté longtemps hors ligne) n'est pas notifiée. La fonction ne journalise que des compteurs.

## Liens d’invitation

Les invitations (#100) sont des liens `https://aquagenda-website.vercel.app/join/#<jeton>` (et `/en/join/`, `/de/join/`, `/it/join/`, `/es/join/`). L’hôte est écrit à deux endroits, le manifeste et `InvitationLink` ; un test vérifie qu’ils concordent. En changer demande une nouvelle version de l’app.

- Android n’ouvre ces liens directement dans l’app que si `/.well-known/assetlinks.json`, servi par le site, contient l’empreinte du certificat de signature de Google Play. Après une installation depuis Google Play : `adb shell pm get-app-links com.maximerollin.aquagenda` doit afficher `verified`.
- Une version installée depuis Android Studio n’est pas vérifiée, c’est normal : `adb shell am start -a android.intent.action.VIEW -d "<lien>" com.maximerollin.aquagenda`.
- Le partage est proposé sur toutes les pistes. Avant de publier une version qui le propose, appliquer `20261218100000_aquarium_recovery.sql` : sans elle, un propriétaire qui supprime son compte efface l’Aquarium de tous ses participants.

## Qualification locale

`GITHUB_RUN_ID=<id-unique> python3 tools/ci/backend.py prepare`, puis `verify`, puis `stop` avec le même identifiant. Ne jamais lancer/reset/stop directement le projet Supabase historique du dépôt. L’outil refuse de reprendre un répertoire existant. Seules les valeurs publiques du backend sont exportées vers GITHUB_ENV.

`tools/qualification/installations.py --help` qualifie l’export/import entre deux bases dédiées dans le même package, avec reprise après arrêt de processus. Ce protocole ne prouve pas une synchronisation entre deux appareils physiques.

Avant production, restent nécessaires : configuration des comptes externes, politique de confidentialité publiée incluant les prestataires, parcours TalkBack manuel, routine réelle et transactions Play de test. Les tests locaux ne constituent pas une preuve de paiement réel ni d’exécution réussie de GitHub Actions.
