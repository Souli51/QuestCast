# QuestCast

Diffuse l'écran du Meta Quest 2 vers un téléphone ou un PC, en Wi-Fi local.
Rien à installer côté spectateur : il ouvre une page dans son navigateur.

## Obtenir l'APK

**GitHub** : crée un dépôt privé, envoie tout ce dossier (y compris `.github`), ouvre l'onglet
Actions, attends la fin, puis télécharge `QuestCast-apk`.

**Android Studio** : ouvre le dossier, puis Build > Build APK(s).

## Installer sur le casque

1. Active le mode développeur du casque.
2. Branche le casque en USB et accepte la demande dans le casque.
3. Lance `adb install -r app-debug.apk`, ou glisse l'APK dans SideQuest.

## Utiliser

1. Ouvre QuestCast dans le casque (section des sources inconnues) et choisis 720p ou 1080p.
2. Accepte l'autorisation « micro » (Android range le son des applis dessous, ton micro n'est pas capté), puis la capture d'écran.
3. Sur l'autre appareil, ouvre l'adresse affichée et entre le code.
4. Lance ton jeu : la diffusion continue.

## Réduire la latence

- Wi-Fi 5 GHz, box proche. Le PC en Ethernet, c'est encore mieux.
- Reste en 720p si l'image saccade.

## Limites de la version 1.1

- Les applis qui interdisent la capture audio restent muettes.
- Un seul spectateur à la fois.
- Les applis qui bloquent la capture donnent une image noire.

## En cas de problème

`adb logcat -s QuestCast` affiche les messages de l'appli.
