#!/usr/bin/env bash
# Gemini API 키를 안경 앱 설정(config.json)에 넣고, 마이크 권한을 주고, 앱을 다시 시작한다.
# 사용: tools/set_key.sh            → 키를 화면에 보이지 않게 입력받음 (권장)
#       tools/set_key.sh "" gemini-3.6-flash   → 모델만 바꿀 때 (키는 입력받음)
# 키는 이 PC 에 파일로 남기지 않는다.
set -e
PKG=com.will.talkprompter
DST=/sdcard/Android/data/$PKG/files
MODEL="$2"
KEY="$1"
if [ -z "$KEY" ]; then
  read -rsp "Gemini API 키를 붙여 넣고 Enter: " KEY; echo
fi
[ -z "$KEY" ] && { echo "키가 비어 있습니다."; exit 1; }

# 앱 폴더가 없으면 한 번 실행해서 만들게 함
adb shell am start -n $PKG/.MainActivity >/dev/null
sleep 2

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
adb pull $DST/config.json "$TMP/config.json" >/dev/null 2>&1 || echo '{}' > "$TMP/config.json"
KEY="$KEY" MODEL="$MODEL" python3 - "$TMP/config.json" <<'PY'
import json, os, sys
p = sys.argv[1]
try:
    c = json.load(open(p, encoding='utf-8'))
except Exception:
    c = {}
c['apiKey'] = os.environ['KEY']
if os.environ.get('MODEL'):
    c['model'] = os.environ['MODEL']
json.dump(c, open(p, 'w', encoding='utf-8'), ensure_ascii=False, indent=2)
PY
adb push "$TMP/config.json" $DST/config.json >/dev/null
adb shell pm grant $PKG android.permission.RECORD_AUDIO || echo "(마이크 권한은 앱에서 직접 허용해 주세요)"
adb shell am force-stop $PKG
adb shell am start -n $PKG/.MainActivity >/dev/null
echo "완료: 키를 넣고 앱을 다시 시작했습니다."
