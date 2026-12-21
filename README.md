# 차량 2분할 (CarSplit)

안드로이드 10(API 29) 기반 차량 헤드유닛에서 두 앱을 나란히 띄우는 **2분할 런처**입니다.
앱 조합과 분할 비율을 차 안에서 직접 고르고 저장할 수 있습니다.

- 패키지: `com.car.splitlauncher`
- minSdk 26 / targetSdk 29 / compileSdk 34
- Kotlin + XML 레이아웃 (외부 라이브러리 최소화: core-ktx, appcompat, material, recyclerview)
- 버전: **v1.3.0 (BYD DiLink 대응)**
- 설치 파일: GitHub Releases `v1.3.0` → `CarSplit-v1.3.0-dark.apk`

## v1.3.0 변경 — BYD DiLink 대응

BYD DiLink(안드로이드 10) 헤드유닛은 시스템 설정에서 접근성 메뉴와 `ACTION_ACCESSIBILITY_SETTINGS` 인텐트를 숨겨 두어,
v1.2.0에서 `접근성 설정 화면을 열 수 없습니다.` 오류가 났습니다. UI 디자인(피클 매트 다크)은 그대로 유지하면서 다음을 추가했습니다.

1. **접근성 없이 분할 실행 폴백 (`FallbackSplitLauncher`)**
   - 접근성 서비스가 꺼져 있어도 `▶ 실행`을 막지 않고 직접 다중창 인텐트로 2분할을 시도합니다.
   - 1단계: 왼쪽/위 앱을 `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TOP`으로 실행
   - 2단계: 짧은 지연(타이밍 설정의 `분할화면 진입 대기`) 후 오른쪽/아래 앱을
     `FLAG_ACTIVITY_LAUNCH_ADJACENT | FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_MULTIPLE_TASK`(+ `ActivityOptions.makeBasic()`)로 실행
   - 3단계: `launchBounds`가 지원되는 기기에서는 비율에 맞는 좌/우·상/하 `Rect`도 보조 옵션으로 시도(try/catch)
   - 접근성이 켜져 있으면 기존 `GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN` + `dispatchGesture` 흐름을 그대로 사용합니다.
2. **`권한 켜기` 다단계 폴백 + `ADB 명령어 복사` 다이얼로그**
   - `ACTION_ACCESSIBILITY_SETTINGS` 실패 시 `Settings$AccessibilitySettingsActivity` → `SubSettings`(`:settings:show_fragment=AccessibilitySettings`) → `ACTION_APPLICATION_DETAILS_SETTINGS` → `ACTION_SETTINGS` 순으로 시도
   - 직접 접근성 화면이 열리지 않으면 피클 다크 톤 다이얼로그 안내: 설명, `ADB 명령어 복사`, `설정(앱 정보) 열기`, `접근성 없이 먼저 써 보기`
   - 복사되는 명령: `adb shell settings put secure enabled_accessibility_services com.car.splitlauncher/com.car.splitlauncher.SplitScreenService && adb shell settings put secure accessibility_enabled 1`
3. **첫 실행 1회 안내** — SharedPreferences `seen_v13_onboarding` 미설정이고 접근성이 꺼져 있을 때 위 다이얼로그를 한 번만 표시

## 디자인 — Pickle Minimal Dark UI

과한 네온·시안·인디고 그라데이션과 두꺼운 흰색 광택 림을 모두 걷어내고, 깊은 매트 다크 캔버스 위에
낮은 대비의 카드와 오프화이트 포인트 버튼만 남긴 미니멀 다크 UI입니다.

- **캔버스** (`bg_glass_canvas.xml`): 깊은 매트 다크 `#0D0F12` 단색. 상태바·내비게이션바까지 투명 edge-to-edge.
- **1차 카드** (`bg_glass_card.xml`, `bg_glass_dialog.xml`): `#16181D`, 라운드 24dp, 1dp `#23262E` 테두리.
- **2차 표면** (입력창·아이콘 타일·앱 선택 패널·목록 행): `#1F2229`, 라운드 18dp, 1dp `#2B2F38` 테두리.
- **텍스트**: 기본 `#F3F4F6`, 보조 `#8B929E`, 캡션 `#636A76`.
- **주요 버튼** (`실행`, `저장`, 선택된 비율 칩): 솔리드 오프화이트 `#F3F4F6` 필 + 차콜 글자 `#111317`.
- **보조 버튼** (`편집`, `타이밍 설정`, `뒤로`, `맞바꾸기`, `좌우/상하`, 비선택 칩): 매트 다크 `#23262E` + 1dp `#323640` 테두리 + `#E5E7EB` 글자.
- **삭제 버튼** (`bg_delete_pill.xml`): 다크 로즈 `#26191B` + 1dp `#3D2427` 테두리 + `#F28B82` 글자.
- **상태 점**: 켜짐 `#172B22` 둥근 사각 배경 + `#34D399` 점, 꺼짐 `#1F2229` 배경 + `#636A76` 점.
- **비율 미리보기 패널** (`bg_preview_container/first/second.xml`, `bg_glass_preview_handle.xml`): 컨테이너 `#111317`(`#262A33`), 왼쪽/위 `#242830`(`#343A46`), 오른쪽/아래 `#1A1D24`(`#2B303A`), 중앙 핸들 `#E5E7EB` 캡슐.
- **커스텀 SeekBar** (`progress_glass_track.xml`, `thumb_glass.xml`): 트랙 `#262930`, 진행 바 `#F3F4F6`, 썸 `#FFFFFF` 원 + `#0D0F12` 테두리.
- **`+ 새 조합 추가` 플로팅 캡슐** (`bg_glass_add_pill.xml`): `#E61C1F25` + 미세 `#33FFFFFF` 테두리 + `#F3F4F6` 글자.
- **런처 아이콘** (`ic_launcher_background.xml`, `ic_launcher_foreground.xml`): `#0D0F12` 배경 위 라운드 화이트(`#F3F4F6`) + 다크(`#343944`) 분할 패널.
- **화면 구성**: 메인 화면은 상태 카드 + 프리셋 카드(아이콘 그룹·조합 이름·앱 이름·비율/방향 칩·`▶ 실행`·`편집`·`삭제`). 편집 화면은 세로(기본)와 가로(`layout-land`) 2단 구성을 모두 제공합니다.

## 주요 기능

1. **프리셋 목록 (MainActivity)**
   - 접근성 권한 상태 카드(상태 점·안내·`설정 열기`) 및 설정 이동 버튼
   - 저장된 조합 카드: 앱 아이콘/이름, 조합 이름, 비율(예 `6:4`), 방향(좌우/상하), `실행`·`편집`·`삭제` 버튼
   - `+ 새 조합 추가` 버튼
   - 기본 샘플: `네이버지도 + 유튜브뮤직` (6:4, 좌우)
   - 타이밍 설정: 분할화면 진입 대기(900ms), 두 번째 앱 실행 대기(1000ms), 비율 드래그 대기(900ms), 드래그 시간(350ms), 비율 자동 드래그 ON/OFF
2. **프리셋 편집 (PresetEditorActivity)**
   - 이름 입력(비워 두면 `앱1 + 앱2` 자동 생성)
   - 왼쪽/상단·오른쪽/하단 앱 선택 → 설치 앱 검색 피커(아이콘·이름·패키지명)
   - 좌우 ↔ 상하 전환, 앱 맞바꾸기(⇄)
   - 빠른 비율 버튼 `3:7` `4:6` `5:5` `6:4` `7:3` + 슬라이더(25%~75%) + 실시간 미리보기
3. **접근성 분할화면 서비스 (SplitScreenService)**
   - 첫 앱 실행 → 대기 → 분할화면 전환 → 대기 → 두 번째 앱 인접 창 실행
   - 비율이 50%와 2% 이상 다르면 분할선을 제스처(드래그)로 끌어 비율 조정 시도
4. **저장**: SharedPreferences에 프리셋 JSON 배열 + 타이밍 설정 저장 (v1.0.0·v1.1.0 저장 데이터와 호환, 키 변경 없음)

## 안내 (솔직한 한계)

안드로이드 10 기본 분할화면은 OS가 분할선을 제어하기 때문에, 기기에 따라 30%·50%·70%로 스냅되거나
수동 조절만 가능할 수 있습니다. 자동 드래그가 어떤 기기에서는 원하는 비율로 정확히 붙지 않을 수 있습니다.

## 설치 방법

1. GitHub Releases(`v1.3.0`)에서 `CarSplit-v1.3.0-dark.apk`를 내려받아 헤드유닛에 설치(출처를 알 수 없는 앱 설치 허용)
   - v1.0.0·v1.1.0·v1.2.0과 같은 패키지·같은 debug 서명이라 기존 앱 위에 덮어쓰기 설치가 가능합니다. 저장된 조합은 그대로 유지됩니다.
2. 앱 실행 → `권한 켜기` → 목록에서 `차량 2분할 화면 나누기` 서비스 켜기
   - DiLink에서 접근성 메뉴가 숨겨져 열리지 않으면 안내 다이얼로그의 `ADB 명령어 복사`를 사용하거나, 접근성 없이 그대로 `실행`을 눌러 보세요.
3. 프리셋 `실행`을 누르고, 기기에 맞게 `타이밍 설정`과 비율을 조절

## 빌드

로컬(Gradle 8.7 + JDK 17 + Android SDK 34):

```
gradle :app:assembleDebug --no-daemon
```
