#!/usr/bin/env bash
# CI only. Refuse an existing server directory, bind to loopback and whitelist the local test clients.
set -euo pipefail
platform="$1"
version="$2"
upgrade="${3:-}"
mkdir smoke
mkdir -p smoke/plugins/CloverCheck
cp dist/CloverCheck-*.jar smoke/plugins/
fetch=(curl -fsSL --retry 4 --connect-timeout 20 --max-time 180
  -A "CloverCheck-CI/1.3.0 (https://github.com/slyphmp4/CloverCheck)")

case "$platform" in
  paper)
    case "$version" in
      26.2) build=135 ;;
      26.3) build=277 ;;
      26.4) build=71 ;; # 26.4 alpha, distinct from 26.4.1
      *) exit 2 ;;
    esac
    meta="$("${fetch[@]}" "https://fill.papermc.io/v3/projects/paper/versions/$version/builds/$build")"
    url="$(jq -er '.downloads["server:default"].url' <<< "$meta")"
    sha="$(jq -er '.downloads["server:default"].checksums.sha256' <<< "$meta")"
    "${fetch[@]}" "$url" -o smoke/server.jar
    printf '%s  %s\n' "$sha" smoke/server.jar | sha256sum --strict --check
    ;;
  purpur)
    [[ $version == 26.4 ]]
    "${fetch[@]}" "https://api.purpurmc.org/v2/purpur/26.4/2667/download" -o smoke/server.jar
    echo '0a0720b1cb2f372c6f4c9019b390e5eb38fbfa30a222c6e79798ccd571733b03  smoke/server.jar' | sha256sum --strict --check
    ;;
  cardboard)
    mkdir smoke/mods
    loader=0.20.1
    case "$version" in
      26.2)
        loader=0.19.3
        api=0.161.0+26.2
        bridge=26.2.27
        sha=04289962aeeff84201afdf5b5d02e40a89acdff33fc00ccae4f06d6ddd1e938a ;;
      26.3)
        api=0.166.2+26.3
        bridge=26.3.1
        sha=3b9d4fee10978c2317ab3232100ddfaedd913f62d620ed59a11d4e8173ab2b68 ;;
      26.4)
        api=0.169.3+26.4
        bridge=26.4.1
        sha=518486d3156979914e6d65e08733d67fad05c4fbb6cbaf2622fc6ee3667ea8dc ;;
      *) exit 2 ;;
    esac
    "${fetch[@]}" "https://meta.fabricmc.net/v2/versions/loader/$version/$loader/1.1.2/server/jar" -o smoke/server.jar
    "${fetch[@]}" "https://github.com/slyphmp4/Cardboard/releases/download/v$bridge/Cardboard-$bridge.jar" -o smoke/mods/Cardboard.jar
    printf '%s  %s\n' "$sha" smoke/mods/Cardboard.jar | sha256sum --strict --check
    api_meta="$("${fetch[@]}" "https://api.modrinth.com/v2/project/P7dR8mSH/version?game_versions=%5B%22$version%22%5D&loaders=%5B%22fabric%22%5D")"
    file="$(jq -ec --arg api "$api" 'first(.[] | select(.version_number == $api) | .files[] | select(.primary))' <<< "$api_meta")"
    "${fetch[@]}" "$(jq -er .url <<< "$file")" -o smoke/mods/fabric-api.jar
    printf '%s  %s\n' "$(jq -er .hashes.sha512 <<< "$file")" smoke/mods/fabric-api.jar | sha512sum --strict --check
    ;;
  *) exit 2 ;;
esac

if [[ "$upgrade" == 1.1.1 ]]; then
  "${fetch[@]}" https://github.com/slyphmp4/CloverCheck/releases/download/v1.1.1/CloverCheck-1.1.1.jar -o smoke/CloverCheck-1.1.1.jar
  echo 'b79ec5e56bcc23a093bdd0702a4c442478498f539582dcfb7ba01c39c6c351af  smoke/CloverCheck-1.1.1.jar' | sha256sum --strict --check
fi

printf 'eula=true\n' > "smoke/eula.txt"
cat > "smoke/server.properties" <<'EOF'
online-mode=false
white-list=true
enforce-secure-profile=false
server-ip=127.0.0.1
server-port=25565
network-compression-threshold=-1
view-distance=2
simulation-distance=2
difficulty=peaceful
level-type=minecraft:flat
generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}]}
EOF
python3 - <<'PY'
import hashlib, json, uuid, zipfile
from pathlib import Path
root = Path("smoke")
def offline(name):
    key = hashlib.md5(("OfflinePlayer:" + name).encode()).digest()
    return dict(name=name, uuid=str(uuid.UUID(bytes=key, version=3)))
players = [offline(name) for name in ("CloverOne", "CloverTwo", "CloverThree")]
(root / "whitelist.json").write_text(json.dumps(players))
(root / "ops.json").write_text(json.dumps([dict(players[0], level=4, bypassesPlayerLimit=False)]))
dist = root / "CloverCheck-1.1.1.jar"
if not dist.exists():
    dist = next((root / "plugins").glob("CloverCheck-*.jar"))
with zipfile.ZipFile(dist) as jar:
    for name in ("config.yml", "messages.yml", "chat.yml"):
        text = jar.read(name).decode()
        if name == "config.yml":
            text = text.replace('policy: "EXECUTE_COMMANDS"', 'policy: "NOTIFY_ONLY"')
            text = text.replace("tempban %player% 3d Читы, признался", "say CC_CONFIRMED_%player%")
            assert 'policy: "NOTIFY_ONLY"' in text and "CC_CONFIRMED_" in text
        (root / "plugins/CloverCheck" / name).write_text(text)
PY
