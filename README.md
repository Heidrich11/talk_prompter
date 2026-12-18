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

> **길게 누르기는 쓰지 않습니다.** Rokid 안경은 길게 누르면 시스템의 "Hi Rokid" 비서가 실행됩니다.

| 화면 | 탭 | 스와이프 | 더블탭 |
|---|---|---|---|
| 대기 | 고른 항목 실행 | 항목 고르기: **상대 말 듣기 / 내가 먼저 말하기 / 상황** | 메뉴 |
| 듣는 중 | 지금 보내기 | – | 취소 |
| 결과 | **이 답변으로 말하기** | 다른 답변 | 메뉴 (★ 저장 포함) |
| 말하기 | 상대 답 듣기 | 뒤로: 다시 고르기 | 메뉴 (★ 저장 포함) |
| 즐겨찾기 | 닫기 | 넘기기 | 메뉴 (삭제 포함) |

- **듣기**는 말이 끝나고 약 1.2초 조용하면 자동으로 보냅니다. 탭하면 바로 보냅니다 (자동 감지가 안 돼도 보냄).
- **내가 먼저 말하기**: 한국어로 "여기 화장실이 어디인가요?"처럼 말하면 일본어 표현 2~3개를 보여 줍니다.
  고른 뒤 탭하면 상대의 대답을 듣고 대화가 이어집니다.
- **상황**: 일반 / 역·교통 / 식당·카페 / 호텔 / 쇼핑 / 관광지.
- 앞의 대화 내용을 기억해서 이어지는 답변을 만듭니다. 메뉴 → *대화 새로 시작* 으로 초기화.
- 화면 맨 아래 줄에 마지막 입력 신호와 **마이크 상태(최대 음량 / 기준 / 입력 소스)**가 표시됩니다.

### 마이크 문제 확인

```bash
# 권한: granted=true 가 나와야 함
adb shell dumpsys package com.will.talkprompter | grep RECORD_AUDIO
# 권한 주기
adb shell pm grant com.will.talkprompter android.permission.RECORD_AUDIO
```

| 화면 메시지 | 뜻 | 조치 |
|---|---|---|
| 마이크에 소리가 전혀 들어오지 않습니다 (완전 무음) | 다른 앱이 마이크를 잡고 있음 | Hi Rokid 비서 화면을 닫고 앱을 다시 실행 |
| 말소리를 듣지 못했어요 · 최대 음량 < 기준 | 마이크 음량이 작음 | `config.json`의 `micThreshold`를 최대 음량보다 낮게 (예: 120) |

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
| `micThreshold` | 250 | 이 음량보다 커야 말소리로 봄. 마이크가 작으면 낮추기 |
| `textScale` | 1.0 | 글자 크기 배율 |
| `swipeInvert` | false | 스와이프 방향 반전 |
| `showKeyDebug` | true | 하단 입력 신호 표시 |
| `requestTimeoutMs` | 60000 | 응답 대기 시간 |
| `thinking` | `low` | Gemini 생각 단계. 느리면 `minimal`, 문제 있으면 `off` |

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
| 말소리를 듣지 못했어요 | 위의 *마이크 문제 확인* 참고 |

## 빌드

`main` 브랜치에 push 하면 GitHub Actions 가 APK 를 빌드해 Releases 에 올립니다.
