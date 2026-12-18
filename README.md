# Talk Prompter — Rokid Glasses 일본어 대화 프롬프터

일본 여행 중 상대방(역무원, 점원 등)의 일본어를 들으면
**상대 말(일본어) + 한국어 자막**과 **내가 이어서 할 답변 2~3개(일본어 · 한글 발음 · 뜻)**를 안경에 보여 줍니다.

```
[역·교통]  ·  대화 1턴
3番線から山手線に乗ってください
3번 승강장에서 야마노테선을 타세요
※ 3번 승강장, 야마노테선
답변 1/3
ありがとうございます。何分くらいかかりますか？
아리가토- 고자이마스. 난푼 쿠라이 카카리마스카?
감사합니다. 몇 분 정도 걸리나요?
```

![아이콘](docs/icon_preview.png)

음성 인식 · 번역 · 답변 생성은 Gemini API 호출 한 번으로 처리합니다.
녹음한 음성은 메모리에서만 쓰고 파일로 저장하지 않습니다.

## 조작 (오른쪽 터치패드)

| 화면 | 탭 | 스와이프 | 길게 | 더블탭 |
|---|---|---|---|---|
| 대기 | 상대 말 듣기 | 상황 바꾸기 | **내가 먼저 말하기 (한국어)** | 메뉴 |
| 듣는 중 | 지금 보내기 | – | 취소 | 취소 |
| 결과 | **이 답변으로 말하기** | 다른 답변 | ★ 즐겨찾기 | 메뉴 |
| 말하기 | 상대 답 듣기 | 뒤로: 다시 고르기 | ★ 즐겨찾기 | 메뉴 |
| 즐겨찾기 | 닫기 | 넘기기 | 삭제 | 메뉴 |

- **듣기**는 말이 끝나고 약 1.2초 조용하면 자동으로 보냅니다. 상대가 길게 말하면 탭해서 바로 보내도 됩니다.
- **내가 먼저 말하기**: 한국어로 "신주쿠역 가는 법 물어봐 줘"처럼 말하면 일본어 표현 2~3개를 보여 줍니다.
- **상황**: 일반 / 역·교통 / 식당·카페 / 호텔 / 쇼핑 / 관광지. 고른 상황에 맞춰 답변이 나옵니다.
- 앞의 대화 내용을 기억해서 이어지는 답변을 만듭니다. 메뉴 → *대화 새로 시작* 으로 초기화.
- 화면 맨 아래 `입력:` 줄에 터치패드 신호가 표시됩니다. 방향이 반대면 `config.json`의 `"swipeInvert": true`.

## 설치 (Mac, 데이터 케이블 연결)

```bash
# 1. APK 설치
curl -L -o TalkPrompter.apk https://github.com/Heidrich11/talk_prompter/releases/latest/download/TalkPrompter.apk
adb install -r TalkPrompter.apk

# 2. 키 넣기 + 마이크 권한 + 앱 재시작 (키는 화면에 안 보이게 입력)
bash tools/set_key.sh
```

케이블 없이 Hi Rokid 앱 → 도구 상자 → 안경 앱 관리 → 새 앱 설치로 APK를 넣을 수도 있지만,
**키 설정과 마이크 권한(2단계)은 케이블로 한 번 해 줘야 합니다.**

## 인터넷

Gemini 를 부르므로 안경이 인터넷에 연결돼 있어야 합니다.
여행 중에는 폰 핫스팟이나 포켓와이파이에 안경을 연결해 두세요.

## 설정 (`/sdcard/Android/data/com.will.talkprompter/files/config.json`)

| 키 | 기본값 | 설명 |
|---|---|---|
| `apiKey` | "" | Gemini API 키 (`tools/set_key.sh`로 넣기) |
| `model` | `gemini-3.6-flash` | 모델 이름. 404 오류가 나면 쓸 수 있는 모델명으로 바꾸기 |
| `replyCount` | 3 | 답변 후보 수 (2~3) |
| `silenceMs` | 1200 | 이만큼 조용하면 말이 끝난 것으로 봄 |
| `maxRecordMs` | 20000 | 최대 녹음 길이 |
| `noSpeechTimeoutMs` | 8000 | 이 시간 동안 말소리가 없으면 취소 |
| `textScale` | 1.0 | 글자 크기 배율 |
| `swipeInvert` | false | 스와이프 방향 반전 |
| `showKeyDebug` | true | 하단 입력 신호 표시 |
| `requestTimeoutMs` | 30000 | 응답 대기 시간 |

설정을 바꾼 뒤:
```bash
adb pull /sdcard/Android/data/com.will.talkprompter/files/config.json
# 편집 후
adb push config.json /sdcard/Android/data/com.will.talkprompter/files/config.json
adb shell am force-stop com.will.talkprompter && adb shell am start -n com.will.talkprompter/.MainActivity
```
`config.json`에는 키가 들어 있으니 저장소에 커밋하지 마세요 (`.gitignore`에 포함).

## 비용

결제 계정을 연결하지 않은 Google AI Studio 프로젝트의 키를 쓰면 무료 등급으로만 동작해 요금이 나올 수 없습니다.
하루 요청 수 한도가 있고, 무료 등급 데이터는 Google 제품 개선에 쓰일 수 있습니다.
한도에 걸리면 화면에 "무료 사용 한도" 메시지가 나옵니다.

## 오류 메시지

| 메시지 | 조치 |
|---|---|
| API 키가 없습니다 | `bash tools/set_key.sh` |
| 마이크 권한이 필요합니다 | `adb shell pm grant com.will.talkprompter android.permission.RECORD_AUDIO` |
| 모델을 찾을 수 없습니다 | `config.json`의 `model` 변경 |
| 네트워크 연결을 확인하세요 | 안경 Wi-Fi / 핫스팟 확인 |
| 말소리를 듣지 못했어요 | 상대에게 조금 가까이, 또는 `silenceMs`·`noSpeechTimeoutMs` 조정 |

## 빌드

`main` 브랜치에 push 하면 GitHub Actions 가 APK 를 빌드해 Releases 에 올립니다.
