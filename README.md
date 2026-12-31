# CarSplit (차량 2분할 런처)

안드로이드 10(API 29) 기반 차량 헤드유닛에서 두 앱을 나란히 띄우는 **2분할 런처**입니다.
앱 조합과 분할 비율을 차 안에서 직접 고르고 저장할 수 있습니다.

- 패키지: `com.car.splitlauncher`
- minSdk 26 / targetSdk 29 / compileSdk 34
- Kotlin + XML 레이아웃 (외부 라이브러리 최소화: core-ktx, appcompat, material, recyclerview)
- 버전: **v1.5.4 (mode=4 왼쪽 앱 고착 수정 — primary 승격 · 전체화면 경유 재진입)**
- 설치 파일: GitHub Releases `v1.5.4` → `CarSplit-v1.5.4-dark.apk`

## v1.5.4 변경 — mode=4 왼쪽 앱 고착 수정 (primary 승격 · 전체화면 경유 재진입)

v1.5.3의 도킹 스택 검증·빠진 쪽 재투입, v1.5.2의 빠른 폴링(첫 40ms → 80ms)·타이밍 수치 메뉴 제거·사이드바·3×2 그리드·배경화면·센트리 모드·오토스타트·앱 내 업데이트·홈 화면 바로가기·미디어 자동재생과 기존 debug 서명(RSA ADB 키 포함)은 그대로입니다. **UI는 바꾸지 않았습니다.**

실차 진단 `primary-initial task=18 mode=4` — 왼쪽 앱(네이버지도)이 이전 분할의 오른쪽(`split-screen-secondary`, mode=4)에 남아 있어 왼쪽 자리에 BYD 기본 선택창만 뜨고 오른쪽에 `YT Music`만 도킹되던 버그를 고쳤습니다.

1. **원인** — Android 10 `ActivityStarter.setTargetStackAndMoveToFrontIfNeeded()` 는 `am start --user 0 --windowingMode 3 -n '<left>'` 로 이미 살아 있는 task 를 옮길 때, `FLAG_ACTIVITY_LAUNCH_ADJACENT` 가 없으면 다른 스택으로 reparent 하지 않고 `bringToFrontInsteadOfAdjacentLaunch` 로 현재 스택만 앞으로 가져옵니다. 그래서 mode=4 에 남은 왼쪽 task 는 `--windowingMode 3` 으로 primary 에 들어가지 못했고, v1.5.3 의 `primary-dock` 확인이 실패해도 그대로 두 번째 앱을 도킹해 왼쪽 선택창 + 오른쪽 앱 상태가 남았습니다(v1.5.3 `reinject-left` 도 같은 `am start --windowingMode 3` 폴백에 의존).
2. **mode=4 고착 감지** (`SplitCommands.stuckInSecondary` / `needsPrimaryPromotion`) — `primary-initial` task 상태가 `mode=4` 면 전체화면 고스트 경로 대신 전용 승격 경로로 진입합니다.
3. **primary 승격** (`AdbConnector.promoteLeftFromSecondary`) — ① `dumpsys` 에서 실제 `split-screen-primary` 스택 id 를 찾아(없으면 `SplitGhostActivity` 로 먼저 생성) `am stack move-task <taskId> <primaryStackId> true` → `waitForMode(..., 3)` → 실패 시 `move-task` 재시도 ② 그래도 mode 3 이 아니면 **전체화면 스택**(`findFullscreenStackId`, 홈 스택 제외)으로 `am stack move-task` 로 잠깐 뺐다가(전체화면 스택이 없으면 `--windowingMode 1`) 다시 primary(또는 고스트 스택)로 재진입 ③ 마지막으로 `FLAG_ACTIVITY_LAUNCH_ADJACENT`(`-f 0x10001000`)를 붙여 `--windowingMode 3` 재요청. **어느 경로에서도 `am force-stop` 은 쓰지 않아 네이버지도 길안내가 유지됩니다.**
4. **왼쪽 확인 전 오른쪽 앱 투입 금지** — `primary-dock` 확인이 실패하면 task 덤프를 재확인(도킹 스택 파싱에 안 잡혀도 `mode=3` 이면 인정, `mode=4` 는 절대 인정하지 않음)하고 mode=4 면 승격을 한 번 더 시도합니다. 그래도 primary 가 아니면 오른쪽 앱을 도킹하지 않고 `primary-unresolved` 로 실패를 반환합니다. 검증 뒤 `reinject-left` 도 mode=4 고착이면 승격 경로(`promoteLeftFromSecondary`)를 탑니다.
5. **단위 테스트** — `V154FeaturesTest` 16개 추가 포함 **총 176개 통과**(0 failures): 실차 `primary-initial task=18 mode=4` 재현 덤프, `stuckInSecondary`/`needsPrimaryPromotion` 판정, `launchInFullscreen`·`relaunchAdjacentInWindowingMode` 명령, `findFullscreenStackId`(홈 스택 제외·`ActivityStack{... stackId=}` 형식), left secondary→승격→도킹 판정, `AdbConnector` 승격 배선 순서(primary 스택 move-task → 고스트 → move-task 재시도 → 전체화면 경유 → 재진입) 및 force-stop 금지, 왼쪽 고착 시 오른쪽 앱 투입 중단, `reinject-left` 승격 경로, v1.5.3 검증·대기 상한 유지, UI 무변경, 버전 1.5.4.
6. **버전**: `versionCode 19`, `versionName "1.5.4"`.

## v1.5.3 변경 — 분할 자동진입 누락 수정 (도킹 스택 검증 · 빠진 쪽 재투입)

v1.5.2의 빠른 폴링(첫 40ms → 80ms)·타이밍 수치 메뉴 제거·사이드바·3×2 그리드·배경화면·센트리 모드·오토스타트·앱 내 업데이트·홈 화면 바로가기·미디어 자동재생과 기존 debug 서명(RSA ADB 키 포함)은 그대로입니다. **UI는 바꾸지 않았습니다.**

자동 분할 실행 때 왼쪽 앱(티맵 등)이 빠지고 BYD 기본 분할 선택창(`분할 화면 앱만 표시됩니다. 선택하세요`)이 뜨던 버그를 고쳤습니다.

1. **원인** — v1.5.2에서 속도를 올리며 `waitForMode` 폴링 상한이 18회(약 1.4초)로 줄어, 콜드 스타트 앱이나 고스트 `move-task` 직후 앱이 분할 스택에 올라오기 전에 포기했고(`primaryOk=false`), 두 번째 앱은 그대로 도킹된 뒤 `splitOk=false` 로 끝나 앱 밖 폴백(전체화면으로 왼쪽 앱 재실행)이 도킹 스택을 비워 BYD 선택창이 왼쪽 자리에 남았습니다. 또한 두 앱을 넣은 뒤 실제 도킹 스택을 검증하거나 빠진 쪽만 다시 넣는 단계가 없었습니다.
2. **대기 상한 보강** (`SplitCommands.kt`) — 빠른 폴링(40ms → 80ms)은 유지하고 상한만 늘렸습니다. 콜드 스타트 첫 진입 `COLD_POLL_ATTEMPTS = 50`(약 4.0초), 첫 앱 도킹 확인·재투입 확인 `DOCK_CONFIRM_ATTEMPTS = 30`(약 2.4초). 고스트 스택 폴링·`primary-moved`·secondary 도킹 확인에도 적용합니다.
3. **양쪽 도킹 스택 검증** (`SplitCommands.parseSplitStacks` / `splitStacksDumpCommand`, `AdbConnector.executeSplitViaAdb`) — 두 번째 앱을 넣기 전에 첫 앱이 실제 `split-screen-primary` 스택에 올라왔는지 확인하고, 두 앱을 넣은 뒤 `dumpsys activity activities` 로 `split-screen-primary`/`split-screen-secondary` 양쪽에 대상 패키지가 있는지 검증합니다. 왼쪽 스택에 BYD 분할 선택창(런처·`SplitScreen`·`Divider`·`apppicker`/`chooser` 류) 기록이 맨 위에 있으면 왼쪽 앱이 빠진 것으로 봅니다(우리 투명 고스트 `SplitGhostActivity` 는 제외). `dumpsys window windows` 의 표시 창(`mHasSurface=true`·`mViewVisibility=0x0`)도 진단 로그에 남깁니다.
4. **빠진 쪽만 자동 재투입** — 검증에서 한쪽이 빠졌으면 그쪽만 `am stack move-task`(대상 task 가 다른 스택에 있을 때) 또는 `am start --user 0 --windowingMode 3|4` 로 다시 투입하고 최대 2회(`MAX_REINJECT_RETRIES`) 확인합니다. 정상 분할이면 추가 호출 없이 바로 통과합니다.
5. **단위 테스트** — `V153FeaturesTest` 13개 추가 포함 **총 160개 통과**(0 failures): 대기 상한·빠른 폴링 유지, 검증 덤프 명령, 실차 스크린샷 재현 덤프(선택창 primary + YT Music secondary), 선택창 아래에 왼쪽 앱이 있는 경우, 고스트 제외, `ActivityStack{...}` 형식, 오른쪽 누락, 표시 창 파싱, `AdbConnector` 배선 순서(첫 앱 도킹 확인 → 두 번째 앱 → 검증 → 재투입 → 최종 판정), 기존 경로·필수 기능 유지, 버전 1.5.3.
6. **버전**: `versionCode 18`, `versionName "1.5.3"`.

## v1.5.2 변경 — 분할 실행 속도 최적화 · 타이밍 수치 설정 메뉴 제거

v1.5.1의 사이드바·ADB 알약·3×2 그리드와 v1.4.9의 배경화면·센트리 모드·오토스타트·앱 내 업데이트·순수 ADB 분할 엔진, 기존 debug 서명(RSA ADB 키 포함)은 그대로입니다. 사용자 요청 두 가지를 반영했습니다.

1. **분할 실행 속도 최적화** (`SplitCommands.kt`, `AdbConnector.kt`, `TimingSettings.kt`, `PresetStore.kt`, `CameraRestoreService.kt`)
   - **상태 폴링 단축**: `POLL_MS` 250→**80ms**, 첫 확인은 **40ms** 뒤 바로(`FIRST_POLL_MS`, `pollDelayMs(attempt)`), `POLL_ATTEMPTS` 12→**18회** — 최대 대기 3.0초 → **약 1.4초**(`maxPollWaitMs() = 1400ms`). cold 실행·고스트 트릭·secondary 전환의 `waitForMode` 와 고스트 스택 폴링 모두 적용.
   - **`wm size` 셸 왕복 생략**: `realScreenSize()`가 유효(>0)하면 `wm size` 명령을 아예 보내지 않고(`SplitCommands.shouldQueryWmSize` / `resolveScreenSize`), 0일 때만 폴백 조회합니다.
   - **중복 `dumpsys` 조회 최소화**: 고스트 경로에서 다시 읽던 left 앱 taskId 는 이미 읽은 `initial.taskId` 를 재사용하고, secondary 폴백에서는 task 가 없으면 `stackModeDumpCommand` 조회를 건너뜁니다. ADB 인증 재시도 대기 `RETRY_DELAY_MS` 1s→0.5s, 360 카메라 복귀 후 불필요한 여유 900→250ms.
   - 고스트 트릭 · `move-task` · 재시도 · `resize-docked-stack` · `input swipe` 폴백 등 안정 경로는 그대로 유지합니다.
2. **타이밍 수치 설정 메뉴 제거** (`activity_main.xml`, `MainActivity.kt`, `SidebarPolicy.kt`, `dialog_timing.xml` 삭제)
   - 사이드바의 **`타이밍 설정`** 메뉴와 숫자 입력 다이얼로그(`dialog_timing.xml`)를 없앴습니다. 시스템 구역에는 **`설정`** 하나만 남습니다.
   - 사용자가 맞추던 타이밍 수치(분할화면 진입 대기 · 두 번째 앱 실행 대기 · 비율 드래그 대기 · 드래그 동작 시간)는 `TimingSettings` 상수(**300 / 350 / 250 / 180ms**, 비율 자동 드래그 ON)로 고정하고, v1.5.1 이하 SharedPreferences 에 남은 느린 값은 무시하며 고정값으로 덮어씁니다(`TimingSettings.resolvedFrom`, `PresetStore.loadTiming`). `360 카메라 후 분할 자동 복귀`도 항상 ON으로 고정합니다(`CameraRestorePolicy.ALWAYS_ON`).
   - **유지된 필수 기능**: `설정` 다이얼로그의 **`업데이트 확인`**(GitHub Releases OTA · 다운로드/SHA-256 검증/설치), **`오토스타트 설정 열기`** · **`오토스타트 자동 해제 재시도`**, **`마지막 실행 진단 · 탭하여 복사`**, 사이드바 하단 ADB 알약(**`ADB 연결 및 인증`**), **`센트리 모드`**, **`배경화면`**, 홈 화면 바로가기, 사이드바 접기/펼치기, 유튜브뮤직 자동재생은 그대로입니다.
3. **단위 테스트** — `V152FeaturesTest` 10개 추가, 기존 계약 테스트 갱신 포함 **총 147개 통과**(0 failures): 폴링 상수/최대 대기 시간, `wm size` 생략·폴백 판정, `AdbConnector` 배선(폴링·중복 dumpsys 제거·재시도 대기), 타이밍 고정값·예전 저장값 무시, 타이밍 수치 UI 제거, 필수 기능 유지, 버전 1.5.2.
4. **버전**: `versionCode 17`, `versionName "1.5.2"`.

## v1.5.1 변경 — 메인 화면 중복 버튼 제거 · 사이드바 ADB 탭 재연결

v1.5.0의 왼쪽 사이드바·타이밍/설정 분리·미디어 앱 지정·바로가기 줄바꿈과 v1.4.9의 배경화면·센트리 모드·오토스타트·앱 내 업데이트·순수 ADB 분할 엔진, 기존 debug 서명(RSA ADB 키 포함)은 그대로입니다. 2026-12-27 시안(`downloads/carsplit-v1.5.1-main-preview.png`) 승인대로 메인 화면의 중복 컨트롤을 정리했습니다.

1. **헤더의 인라인 `+ 새 조합 추가` 버튼 제거 → 그리드 끝 「추가 카드」로 통합** (`activity_main.xml`, `MainActivity.kt`, `item_preset_add.xml`, `bg_add_preset_card.xml`)
   - 3×2 그리드의 마지막 칸에 **`+ 새 분할 조합 추가`** 빈 카드가 항상 붙습니다(`MainLayoutPolicy.gridItemCount(presetCount) = presetCount + 1`, `addPresetCardIndex`).
   - 조합이 5개면 추가 카드까지 6칸으로 3×2 한 화면에 딱 맞고, 조합이 6개 이상이어도 잘리거나 막히지 않고 마지막 카드로 남아 스크롤로 언제든 추가할 수 있습니다. 조합이 없을 때도 추가 카드 1칸이 바로 보입니다.
   - 카드를 누르면 기존과 같이 `PresetEditorActivity`(새 조합 편집)가 열립니다.
2. **상단 ADB 상태 바 제거** (`activity_main.xml`, `MainActivity.kt`)
   - 헤더 아래의 가로 상태 바(`접근성 켜짐/꺼짐` · `ADB 인증됨` 배지 · `ADB 재연결`/`ADB 인증` · `설정 열기`/`권한 켜기` · 안내 문구)를 통째로 없앴습니다. `설정`은 이미 왼쪽 사이드바에 있습니다.
   - 메인 콘텐츠 헤더는 `분할 조합` + 부제 `15.6인치 FHD · 3×2 프리셋 그리드`만 남겨 카드가 위쪽 여백을 더 쓰도록 했습니다(그리드 상단 간격 6→14dp).
   - ADB 연결 중 안내(USB 디버깅 허용 팝업)는 시작할 때 토스트로 보여 주고, 사이드바 알약이 `연결 중…`으로 바뀝니다.
3. **사이드바 하단 ADB 알약 — 탭하면 ADB 재연결** (`activity_main.xml`, `SidebarPolicy.kt`, `bg_sidebar_adb_pill_on.xml`, `bg_sidebar_adb_pill_off.xml`)
   - 기존 점+문구 줄을 둥근 알약으로 바꾸고, 탭하면 없어진 `ADB 재연결` 버튼과 같은 `startAdbConnect()`를 바로 실행합니다.
   - 두 줄 표시: **`ADB 인증됨` / `탭해서 재연결`**(짙은 초록 `#13291E` + `#2D6A49` 테두리 · `#4ADE80` 글자), 미인증이면 **`ADB 연결 안 됨` / `탭해서 인증`**, 연결 중에는 흐린 **`연결 중…`**.
   - 접힘(68dp) 상태에서는 글자 줄을 숨기고 점만 가운데에 남기며, 펼침·접힘 모두 `contentDescription`(`ADB 인증됨 · 탭해서 재연결` 등)을 붙여 접근성을 유지합니다.
4. **사이드바 `설정` 항목 정리** — `설정`은 아이콘(`⚙`) + `설정` 글자만 두고 `업데이트` 배지·문구가 없음을 레이아웃 테스트로 확인합니다.
5. **단위 테스트** — `V151FeaturesTest` 9개 추가, 기존 테스트 갱신 포함 **총 137개 통과**(0 failures): ADB 알약 문구/접근성 설명/접힘·펼침 폭 수용, 그리드 추가 카드 위치·6개 초과 스크롤, 레이아웃 계약(중복 버튼·상태 바 제거, 알약 클릭·두 줄 힌트, `설정`에 업데이트 배지 없음), `MainActivity` 배선, 버전 1.5.1.
6. **버전**: `versionCode 16`, `versionName "1.5.1"`.

## v1.5.0 변경 — 왼쪽 사이드바 · 설정/타이밍 분리 · 미디어 앱 지정 · 바로가기 줄바꿈 개선

v1.4.9의 배경화면·센트리 모드·오토스타트·앱 내 업데이트·순수 ADB 분할 엔진과 기존 debug 서명(RSA ADB 키 포함)은 그대로이며, 저장된 조합(구버전 JSON 포함)은 기본값으로 안전하게 읽힙니다. 2026-12-26 실차(BYD DiLink) 사진 피드백 4가지를 반영했습니다.

1. **왼쪽 사이드바 내비게이션 레일** (`activity_main.xml`, `SidebarPolicy.kt`)
   - 상단 우측에 몰려 있던 알약 버튼(`+ 새 조합 추가` · `타이밍 설정` · `센트리 모드` · `배경화면`)을 OverDrive 대시보드 스타일의 **왼쪽 세로 레일**로 옮겼습니다(펼침 196dp / 접힘 68dp, 접힘 상태는 SharedPreferences `sidebar_collapsed` 에 저장).
   - 구성: 브랜드 헤더(`CarSplit` · `v1.5.0`) → 활성 알약 **`분할 조합`**(오프화이트 `#F3F4F6` 필 + 차콜 글자) → 섹션 `기능`의 **`센트리 모드`** · **`배경화면`** → 섹션 `시스템`의 **`타이밍 설정`** · **`설정`** → 하단 ADB 상태 점(`인증됨` 초록 / `연결 안 됨` 앰버)과 **`‹ 접기` / `› 펼치기`** 토글.
   - 메인 영역: 헤더(분할 조합 + 인라인 `+ 새 조합 추가`) · 콤팩트 상태 바(`ADB 재연결` / `설정 열기`) · 3×2 조합 그리드. 사이드바 폭을 뺀 콘텐츠 폭으로 열 수를 계산해(`SidebarPolicy.contentGridColumns`) 1920×1080(1280×720dp)에서도 3×2가 유지됩니다(작은 태블릿 720dp에서 펼치면 2열, 접으면 3열).
2. **`타이밍 설정` 과 `설정` 메뉴 분리** (`dialog_timing.xml`, `dialog_settings.xml`, `MainActivity.kt`)
   - **`타이밍 설정`**: 대기 시간(ms) 4개(`분할화면 진입 대기` · `두 번째 앱 실행 대기` · `비율 드래그 대기` · `드래그 동작 시간`)와 `분할 비율 자동 드래그` · `360 카메라 후 분할 자동 복귀` 스위치, `저장 / 취소 / 기본값`만 남겼습니다.
   - **`설정`**: **`앱 업데이트`**(현재 버전 · 선택적 GitHub 토큰 · `업데이트 확인` · 진행률 · `업데이트 다운로드 및 설치` — `AppUpdater` 로직 그대로)와 **`오토스타트`**(Doze/BYD 상태 배지 · `오토스타트 설정 열기` · `오토스타트 자동 해제 재시도` — `AutoStartManager` 로직 그대로), `마지막 실행 진단 · 탭하여 복사`, 하단 `CarSplit v1.5.0 (build 15) · Jonghoon88/Car-split` 을 담았습니다.
3. **미디어 앱 지정 · 자동 실행 및 재생** (`Preset.kt`, `MediaConfigPolicy.kt`, `PresetEditorActivity.kt`, `AdbConnector.kt`)
   - 조합 편집 화면(가로·세로 레이아웃 모두)에 체크박스 3개를 추가했습니다: **`앱 1을 미디어 앱으로 지정`** / **`앱 2를 미디어 앱으로 지정`**(상호 배타, 둘 다 해제 가능) / **`지정한 미디어 앱 자동 실행 및 재생`**(미디어 앱을 고를 때만 활성, 해제 시 자동으로 꺼짐). `⇄ 앱 맞바꾸기` 를 누르면 미디어 지정도 함께 자리를 옮깁니다.
   - 프리셋 JSON에 `mediaAppSlot`(0=없음, 1=앱1, 2=앱2) · `autoPlayMedia` 를 저장합니다. v1.4.9 이전 JSON 에는 이 필드가 없어도 0/false 로 읽고, 범위를 벗어난 값이나 미디어 앱 없는 자동 재생은 저장 시 정규화합니다.
   - 분할이 끝나고 잠깐(650ms, 500~800ms 범위) 기다린 뒤 ADB 셸로 `input keyevent 126`(KEYCODE_MEDIA_PLAY)을 한 번 보냅니다(ADB 경로 `AdbConnector.executeSplitViaAdb`, 접근성/폴백 경로 `MainActivity.scheduleMediaAutoPlay`). 실패하거나 시간이 초과돼도 분할 실행에는 영향을 주지 않습니다.
   - 프리셋 카드에는 미디어 앱이 지정돼 있을 때만 작은 배지 **`♪ 자동재생`** / **`♪ 미디어`** 가 붙습니다.
4. **바로가기 라벨 줄바꿈 수정** (`ShortcutHelper.kt`)
   - DiLink 런처에서 `네이버지도 + 유튜브뮤직` 이 `네이버지도 + 유\n튜브뮤직` 처럼 단어 중간에서 잘리던 문제를 막기 위해, 바로가기 라벨은 두 앱 이름 사이에 명시적 줄바꿈을 넣습니다(`네이버지도\n유튜브뮤직`, `shortcutLineLabel` / `lineBreakLabel`). `ShortcutInfo.setShortLabel()` 은 18자를 넘길 때 글자 중간을 자르지 않고 줄 단위로 통째로 담습니다(`shortLabelFor`).
   - 이미 차량에 고정해 둔 바로가기는 다시 `바로가기` 를 눌러 새로 추가해야 새 줄바꿈 라벨이 적용됩니다.
5. **단위 테스트** — `V150FeaturesTest` 17개 추가, 기존 112개 포함 **총 129개 통과**(0 failures): 줄바꿈 라벨/18자 short label, 프리셋 미디어 JSON 왕복·구버전 기본값·잘못된 값 정규화, 앱1/앱2 상호 배타·자동 재생 규칙·재생 명령·카드 배지, 사이드바 폭/접힘/메뉴 라우팅/3×2 그리드 수용, 타이밍·설정 다이얼로그 분리 및 편집기 체크박스 레이아웃 계약, 버전 1.5.0. (JVM 테스트에서 `Preset` JSON 직렬화를 실제로 검증하려고 `testImplementation 'org.json:json:20240303'` 를 추가했습니다 — 앱 APK에는 포함되지 않습니다.)
6. **버전**: `versionCode 15`, `versionName "1.5.0"`.

## v1.4.9 변경 — 배경화면 메뉴 추가 (내장 FHD 2종 · GitHub 원격 연동)

v1.4.8의 오토스타트 관리·센트리 모드·앱 내 업데이트·순수 ADB 분할 엔진·기존 debug 서명은 그대로이며, 저장된 조합·ADB RSA 키도 보존됩니다. 메인 화면 헤더의 `센트리 모드` 옆에 **`배경화면`** 필을 추가했습니다.

1. **`WallpaperActivity.kt` — Pickle Matte Dark 배경화면 화면** (`activity_wallpaper.xml`, `item_wallpaper.xml`, `AspectRatioFrameLayout.kt`)
   - 상단 바: `← 홈으로` · `배경화면` · `15.6인치 FHD · Pictures/CarSplit 자동 저장` · `GitHub 새로고침` · `앨범 열기`.
   - 필터: `전체 (N)` · `앱 내장 (N)` · `GitHub 원격 (N)` + 우측 `마지막 확인: 방금 전 · Jonghoon88/Car-split/wallpapers`.
   - 3열 카드 그리드: 16:9 썸네일(`inSampleSize` 디코딩 + LruCache 로 OOM 방지), 출처 배지(`내장됨` 초록 / `GitHub 원격` 파랑), `적용 중` 배지(SharedPreferences `wallpaper_applied_id`), 제목·부제·용량/오프라인 문구, 주요 버튼 `배경화면 적용`(미캐시 원격은 `다운로드 후 적용`), 보조 버튼 `미리보기`(전체 화면 · 두 손가락 확대 · 탭 닫기) / `Pictures 저장`.
   - 원격 전용 항목이 없으면 목록 끝에 `새 배경화면 자동 추가` 안내 카드를 보여 줍니다(시안의 `전체 (3) / 앱 내장 (2) / GitHub 원격 (1)` 규칙).
2. **`WallpaperRepository.kt` — 내장 카탈로그 · GitHub 원격 manifest · 안전한 다운로드**
   - 내장 2종을 `app/src/main/assets/wallpapers/` 에 포함(오프라인 즉시 사용): `byd-seal-and-ray-pickle-fhd-1920x1080.png`(2,553,967 B, `BYD 씰 & 레이 (야경 피클)`), `byd-seal-pickle-white-night-fhd-1920x1080.png`(2,549,916 B, `BYD 씰 화이트 (야경 피클)`).
   - 저장소 루트 `wallpapers/manifest.json` + 두 PNG 사본을 커밋해 `https://raw.githubusercontent.com/Jonghoon88/Car-split/main/wallpapers/manifest.json` 이 바로 살아 있습니다.
   - **앞으로 새 배경화면은 APK 리빌드 없이**: `wallpapers/` 에 1920×1080 PNG 를 올리고 `wallpapers/manifest.json` 의 `wallpapers` 배열에 항목(`id`·`title`·`subtitle`·`filename`·`url`·`sizeBytes`·`resolution`)을 추가한 뒤 앱에서 `GitHub 새로고침` → `다운로드 후 적용`. (`url` 생략 시 저장소 raw 기본 경로 사용)
   - id 중복 제거(내장 우선, 원격 중복은 먼저 나온 항목), 파일명 검증(ASCII 영숫자·`.`·`_`·`-` + `.png`, 경로 탐색·숨김 파일·다른 확장자 차단), 다운로드 스트리밍 + 상한(30MB) + PNG 매직 바이트(`89 50 4E 47`) 검증, `filesDir/wallpapers/` 캐시, manifest 캐시(`filesDir/wallpapers/manifest.json`).
   - `org.json` 을 JVM 단위 테스트에서 쓸 수 없어 manifest 전용 순수 Kotlin `MiniJson` 파서를 둡니다.
3. **`WallpaperManagerHelper.kt` — Pictures 저장 · 배경화면 적용 · 앨범 열기**
   - `Pictures/CarSplit/<filename>` 저장: Android 10(API 29)+ 은 MediaStore(`RELATIVE_PATH = Pictures/CarSplit`, `IS_PENDING` 1→0, 같은 이름 기존 항목 정리)로 저장해 BYD DiLink `앨범` 앱에 바로 보이고, API 28 이하는 공용 Pictures 폴더 + `MediaScannerConnection`(이때만 `WRITE_EXTERNAL_STORAGE` `maxSdkVersion=28` 사용).
   - 적용: Pictures 저장 → `WallpaperManager.setBitmap()` → `wallpaper_applied_id` 기록 → 토스트 `배경화면 적용 완료 · Pictures/CarSplit/에도 저장됨`. DiLink 이 막거나 `SecurityException`/`IOException` 이면 저장은 유지한 채 다이얼로그로 `앨범 열기`를 안내합니다.
   - `앨범 열기`: 마지막으로 저장한 MediaStore content URI 를 갤러리로 열고, 안 되면 기본 갤러리 앱(`CATEGORY_APP_GALLERY`) → 일반 `image/*` 순으로 시도.
   - `AndroidManifest.xml`: `SET_WALLPAPER` 권한 + `WallpaperActivity` 등록.
4. **단위 테스트 추가 — `V149WallpaperTest` 12개 (기존 100개 포함 총 112개 통과)**
   - 내장 2종 FHD PNG 실제 크기·IHDR 1920×1080·asset/저장소 사본 일치, `wallpapers/manifest.json` 검증, manifest 파싱(정상/오류 항목/깨진 JSON), MiniJson 이스케이프, 내장 우선 중복 제거, 파일명 경로 탐색 차단, `safeChildFile` 경로 확인, PNG 매직 바이트·다운로드 파일 검증, 필터·안내 카드 개수 규칙, `inSampleSize`, 크기/상대 시각 문구.
5. **버전**: `versionCode 14`, `versionName "1.4.9"`.

## v1.4.8 변경 — 오토스타트 관리 + 센트리 모드 기반

v1.4.7의 UI·앱 내 업데이트·순수 ADB 분할 엔진·360 카메라 복귀·기존 debug 서명은 그대로이며, 저장된 조합·ADB RSA 키도 보존됩니다.

1. **오토스타트 관리 (`AutoStartManager.kt`)**
   - `installTag = "${applicationInfo.sourceDir}:${versionCode}"` 로 설치본을 구분하고, `autostart_doze_whitelist_tag` / `autostart_byd_auto_tag` / `autostart_byd_visited_tag` / `autostart_last_diag` / `autostart_attempted_tag` 를 따로 저장합니다.
   - Step A: `dumpsys deviceidle whitelist +com.car.splitlauncher`, `appops set ... RUN_IN_BACKGROUND allow`, `appops set ... RUN_ANY_IN_BACKGROUND allow` 후 `dumpsys deviceidle whitelist` 를 Kotlin 으로 파싱해 확인된 경우에만 Doze 태그 기록.
   - Step B: `pm path com.byd.appstartmanagement`·`pm path com.byd.providers.appops`·`dumpsys package com.byd.providers.appops`·`content query --uri content://appops/` 를 읽기 전용으로 먼저 프로브. `com.car.splitlauncher` 행에 패키지 열 + 정수/불리언 오토스타트 열이 명확하고 권한 거부가 없을 때만 대상 지정 `content update ... --bind <열>=i:0`(BYD 반전 논리: OFF=허용) 후 재조회로 검증되면 `autostart_byd_auto_tag` 기록. 권한 거부·스키마 미인식·검증 실패 시 절대 허용됨으로 표시하지 않고 이유를 `autostart_last_diag` 에 기록.
   - `ADB 인증됨` 상태에서 앱을 열면 설치본당 1회 백그라운드로 자동 시도(새 팝업 유발 안 함; RSA ADB 로직은 건드리지 않음).
   - `타이밍 설정` 에 **오토스타트 카드**: 상태 배지(`자동 허용됨` 초록 / `업데이트 후 확인 필요` 앰버 / `설정 화면 확인함` 중립), Doze·BYD 상태 줄, 안내 팁, `오토스타트 설정 열기`(`com.byd.appstartmanagement` 실행, 없으면 앱 정보 설정 폴백), `오토스타트 자동 해제 재시도`. 진단 복사에 `autostart_last_diag` 포함.
2. **센트리 모드 기반 (`SentryConfig.kt`, `SentryStorage.kt`, `SentryService.kt`, `SentryWebServer.kt`, `BatteryVoltageMonitor.kt`, `SentryActivity.kt`)**
   - 헤더에 `센트리 모드` 필 추가(3×2 그리드는 그대로). Pickle Matte Dark 화면 `SentryActivity`.
   - **모션 감지 녹화·클립 라이브러리**: Camera2 저해상도 YUV 프레임 휘도 그리드(32×24) 프레임 간 차이로 모션 감지(민감도 1~100, 연속 2프레임·쿨다운) → `MediaRecorder` 로 `filesDir/sentry_clips/` 에 MP4 녹화(기본 20초). 카메라 없음/사용 중/권한 없음에도 크래시하지 않고 상태·재시도. 용량 상한(기본 2048MB) 초과 시 오래된 클립부터 FIFO 삭제. 화면에서 목록(시간·크기·길이)·재생(`VideoView`)·단건 삭제·전체 삭제.
   - **내장 PWA 웹 서버**: 순수 Kotlin `ServerSocket` HTTP 서버(기본 포트 8765), 4~8자리 PIN(첫 실행 시 6자리 자동 생성·화면에서 편집, 쿼리·`X-Sentry-Pin` 헤더·Bearer·쿠키 인증). `/`(로그인/PWA), `/manifest.json`, `/api/status`, `/api/clips`, `/api/clips/<name>`(파일명 검증으로 경로 탐색 차단), `/api/snapshot.jpg`(없으면 204), `/api/arm`, `/api/disarm`. `외부 접속 URL (선택)` 에 zrok/Cloudflare 터널 주소 보관. Safari 공유 → `홈 화면에 추가`.
   - **12V 저전압 컷오프**: `dumpsys battery`(mV)·sysfs `voltage_now`(µV)·`BatteryManager` 를 읽어 8.0~16.0V 범위일 때만 12V 전압으로 인정. 읽지 못하면 `실차 확인 필요`(수치를 지어내지 않음). 기준(기본 12.0V) 이하면 센트리를 자동 종료하고 고우선 알림 `12V 저전압 감지 — 센트리 모드를 자동 종료했습니다` + 화면/PWA 경고 배너. 무장 중 30초마다 별도 스레드로 점검.
   - **카메라·BYD 진단**: Camera2 `cameraIdList`·facing·level·YUV/JPEG 해상도 + ADB 읽기 전용(`ls -l /dev/video*`, `dumpsys media.camera`, `getprop`)을 저장·복사.
3. **단위 테스트**: `V148AutoStartTest` 15 · `V148SentryStorageTest` 8 · `V148BatteryVoltageTest` 7 · `V148SentryWebTest` 11 (41개 추가, 기존 59개 포함 총 100개 통과).
4. **버전**: `versionCode 13`, `versionName "1.4.8"`.

## v1.4.7 변경 — GitHub Releases 기반 앱 내 업데이트 (`업데이트 확인` → 다운로드 → SHA-256 검증 → 설치 화면)

v1.4.6의 UI 개편(콤팩트 1줄 상태 바 · 3열×2줄 조합 그리드)을 그대로 담고, 이번에는 **차 안에서 앱이 직접 새 버전을 확인·다운로드·검증해 설치 화면까지 열어 주는 기능**을 추가했습니다. 다크 글래스 피클 UI·앱 이름 `CarSplit`·아이콘·순수 ADB 분할 엔진·바로가기·360 카메라 복귀·기존 debug 서명은 그대로이며 저장된 조합·ADB RSA 키도 보존됩니다.

1. **권한·FileProvider** (`AndroidManifest.xml`, `res/xml/file_paths.xml`)
   - `REQUEST_INSTALL_PACKAGES` 권한 추가(기존 `INTERNET` 유지).
   - `androidx.core.content.FileProvider`를 authority `com.car.splitlauncher.fileprovider`로 등록하고, `files-path`/`cache-path`의 `updates/`를 공유합니다.
2. **업데이트 관리자 (`AppUpdater.kt`)**
   - `https://api.github.com/repos/Jonghoon88/Car-split/releases/latest`를 `Accept: application/vnd.github+json`으로 조회합니다.
   - **선택적 GitHub 토큰**: `타이밍 설정`의 토큰 입력란에 넣은 Fine-grained PAT(`Contents: Read`)를 SharedPreferences(`github_update_token`)에 저장하고 `Authorization: Bearer <token>`로 붙입니다.
     - 저장소가 **PUBLIC**이면 토큰 없이 `browser_download_url`로 조회·다운로드됩니다.
     - 저장소가 **PRIVATE**이고 토큰이 없으면(API 404) "저장소가 비공개이거나 토큰이 필요합니다. 설정에서 토큰을 입력하거나 저장소를 공개로 전환해 주세요."를 표시하고, 토큰이 틀리면(401/403) 토큰·권한 안내를 표시합니다.
     - 토큰이 있으면 PRIVATE 에셋 API 엔드포인트(`asset.url`)에 `Accept: application/octet-stream`으로 요청해 리다이렉트까지 따라가 다운로드합니다.
   - `tag_name`(`v1.4.7` 등)을 숫자 버전으로 파싱해 `BuildConfig.VERSION_NAME`과 비교(`1.4.10 > 1.4.9` 숫자 비교)하고, 더 높을 때만 업데이트 가능 상태로 표시합니다.
   - `.apk` 에셋(이름에 `CarSplit` 포함 우선)을 `filesDir/updates/`로 **스트리밍 다운로드**하고 진행률(%, KB)을 표시합니다.
   - 릴리스 본문의 `SHA-256: <64자리 hex>`를 정규식으로 추출해 다운로드 파일의 SHA-256과 대조합니다. **불일치·해시 없음은 설치를 차단**하고 오류를 표시하며 받은 파일을 삭제합니다.
   - 검증 통과 후 `FileProvider.getUriForFile(...)` + `Intent.ACTION_VIEW` + `application/vnd.android.package-archive` + `FLAG_GRANT_READ_URI_PERMISSION | FLAG_ACTIVITY_NEW_TASK`로 시스템 설치 화면을 엽니다. `canRequestPackageInstalls()`가 false이면 「알 수 없는 앱 설치 허용」 설정 화면(`ACTION_MANAGE_UNKNOWN_APP_SOURCES`)을 열고 안내합니다.
3. **`타이밍 설정` 팝업에 업데이트 영역 추가** (`dialog_timing.xml`)
   - 팝업 내용을 `ScrollView`로 감싸고 맨 위에 **앱 업데이트 카드**를 넣었습니다: 현재 버전(`현재 v1.4.7`), GitHub 토큰 입력란(선택), `업데이트 확인` 버튼, 상태 문구, 진행 막대, 새 버전 발견 시 `업데이트 다운로드 및 설치 (v1.4.7)` 버튼.
4. **릴리스 본문 규칙**: 이 릴리스부터 Release body에 `SHA-256: <APK 64자리 hex>`를 명시합니다.
5. **단위 테스트 추가** — `V147UpdaterTest` 7개: 버전 파싱·비교(`v1.4.6` vs `v1.4.7`, `1.4.10` vs `1.4.9`), SHA-256 추출 정규식(마크다운·대소문자·인증서 지문 오인 방지), SHA-256 알려진 벡터, 해시 대조 결과, APK 에셋/URL 선택, HTTP 오류 안내 문구 (총 59개).
6. **버전**: `versionCode 12`, `versionName "1.4.7"` (`buildFeatures.buildConfig = true`).

## v1.4.6 변경 — UI 레이아웃 개편: 콤팩트 상태 바 · 3열 × 2줄 그리드

차량(BYD DiLink 가로 태블릿, 1280×720dp)에서 한 화면에 조합 6개를 한눈에 보고 누를 수 있도록 메인 화면을 재배치했습니다. 색·다크 글래스 피클 톤·앱 이름 `CarSplit`·아이콘·ReVanced 정렬·순수 ADB 분할 엔진·바로가기·360 카메라 복귀·기존 debug 서명은 그대로이며 저장된 조합·ADB RSA 키도 보존됩니다.

1. **접근성 권한 / ADB 상태 카드를 콤팩트 1줄 바로 축소** (`activity_main.xml`, `bg_glass_bar.xml`)
   - 기존의 세로로 큰 상태 카드와 가로를 꽉 채운 거대한 흰색 `ADB 연결 및 인증` 버튼(50dp)을 없앴습니다.
   - 헤더 아래 48dp 높이의 **알약형 1줄 바**(`#16181D`, 라운드 18dp, 1dp `#23262E`)로 바꿔: 왼쪽에 상태 점(22dp 컨테이너 + 9dp 점) + `접근성 켜짐`(14sp) + `ADB 인증됨` 칩(10sp), 오른쪽에 아담한 버튼 두 개(**34dp 높이**, 12sp 굵게)만 둡니다.
     - ADB 인증됨 → **`ADB 재연결`**(오프화이트 필) / 미인증 → **`ADB 인증`**
     - 접근성 켜짐 → **`설정 열기`**(매트 다크 필) / 꺼짐 → **`권한 켜기`**
   - 안내 문구(`tvAccessibilityHint`)는 **접근성이 꺼졌거나 ADB 인증 대기 중일 때만** 펼치고, 평소에는 숨겨 1줄 바(48dp)를 유지합니다. 꺼짐 상태에서는 상태 점·`접근성 꺼짐` 문구가 경고색(`#E0B15C`)으로 한눈에 보입니다.
2. **조합 카드 3열 × 2줄 그리드 (`GridLayoutManager(3)`, `item_preset.xml`)**
   - `LinearLayout` 한 줄 목록 → `RecyclerView` + `GridLayoutManager`로 바꿔 **화면 폭 600dp 이상(DiLink 가로 약 1280dp)에서 3열**, 좁은 화면(세로·소형)에서는 2열로 표시합니다(`MainLayoutPolicy.gridSpanCount`).
   - 카드(약 406dp × 167dp, 라운드 20dp `bg_glass_card_compact.xml`, 패딩 12dp) 한 장에 필수 요소를 모두 유지:
     - 좌+우 앱 아이콘 합성 타일(30dp 아이콘 2개 + `+`, `#1F2229` 라운드 12dp 42dp 높이)
     - 조합 이름(15sp 굵게, **최대 2줄** 말줄임·최소 2줄 높이 고정으로 행 정렬) / 앱 이름(12sp, 1줄 말줄임)
     - 비율·방향 배지 **`7:3 · 좌우`** (12sp, 둥근 필 하나로 통합 — `Preset.badgeLabel()`)
     - 눈에 띄는 **`▶ 실행`** 버튼(오프화이트 필, 40dp 높이, 15sp, 최소 92dp)
     - 하단 3등분 보조 버튼 **`바로가기` / `편집` / `삭제`** (36dp 높이, 12sp)
3. **`+ 새 조합 추가` 우측 상단 콤팩트 배치** — 헤더(44dp) 오른쪽의 `타이밍 설정`(36dp, 12sp) 옆에 36dp 높이 캡슐(`+ 새 조합 추가`)로 옮겨 그리드를 가리지 않습니다. 헤더 아이콘 타일 56→44dp, 타이틀 26→22sp로 줄였습니다.
4. **여백·간격 조정** — 바깥 패딩 20→16dp(상 10dp·하 14dp), 상태 바↔그리드 간격은 카드 margin 5dp를 포함해 11dp, 카드는 3×2(2행 354dp)가 1280×720dp 화면 콘텐츠 영역에 disclaimer까지 여유 있게 들어갑니다.
5. **단위 테스트 추가** — `V146LayoutTest` 5개: DiLink 1280dp 3열·600dp 미만 2열, 3×2에 6조합 안에 들어가는지, 카드 치수(총 167dp)·화면 수용 높이, `7:3 · 좌우` 배지 문구, 콤팩트 상태 바 라벨/안내 펼침 정책 (총 52개).
6. **버전**: `versionCode 11`, `versionName "1.4.6"`.
7. 레이아웃 예상 이미지: `downloads/CarSplit-v1.4.6-preview.png`(켜짐), `downloads/CarSplit-v1.4.6-preview-off.png`(꺼짐) — 실제 XML 치수·색상에서 Pillow로 그린 시안이며 에뮬레이터 캡처가 아닙니다.

## v1.4.5 변경 — 바탕화면 바로가기 · 360 카메라 분할 자동 복귀

프리셋을 홈 화면(바탕화면)에 바로가기로 고정해 메인 화면 없이 바로 2분할을 실행할 수 있게 하고, 360 카메라(`com.byd.avc/`)가 닫힌 뒤 마지막 분할과 비율을 자동으로 복원하는 기능을 추가했습니다. UI 디자인·색상·앱 이름 `CarSplit`·아이콘·ReVanced 정렬·진단 로그·기존 debug 서명은 그대로이며 저장된 조합·ADB RSA 키도 보존됩니다.

1. **홈 화면 바로가기 (`QuickSplitActivity` 신규 + 프리셋 카드 `바로가기` 버튼)**
   - `AndroidManifest.xml`: `QuickSplitActivity` (`exported=true`, `excludeFromRecents=true`, `launchMode=singleTask`, `taskAffinity=com.car.splitlauncher.profile_run`, `@android:style/Theme.Translucent.NoTitleBar`, intent-filter `com.car.splitlauncher.RUN_PROFILE` + `DEFAULT`).
   - `QuickSplitActivity`는 인텐트 extra `preset_id`(또는 data URI `carsplit://preset/<id>`)로 프리셋을 찾아 **메인 화면을 띄우지 않고** `v1.4.4` 순수 ADB 분할 엔진(`AdbConnector.executeSplitViaAdb`)으로 바로 실행하고 `finish()` 합니다. ADB 미인증이면 메인 화면 안내로 이동합니다.
   - 프리셋 카드 하단에 기존 `편집`·`삭제`와 같은 톤의 작은 **`바로가기`** 버튼을 추가했습니다. 누르면 `ShortcutManager.requestPinShortcut()`으로 고정 요청을 보내고, 런처 확인 창이 뜨면 『추가』를 누르면 됩니다.
   - 바로가기 아이콘은 왼쪽+오른쪽 앱 아이콘을 다크 라운드(`#0F1620`) 배경 위에 나란히 합성한 192×192 비트맵(가운데 네온 민트 구분선)이며, 아이콘이 없으면 CarSplit 아이콘으로 대체합니다(`ShortcutIconFactory`).
   - 프리셋 삭제 시 BYD 런처 대응으로 `android.intent.action.CANCEL_PIN_SHORTCUT` 브로드캐스트를 `com.android.launcher3/com.android.launcher3.ShortcutReceiver`에 extra `package_name=<presetId>`로 보냅니다(try/catch).
2. **360 카메라 분할 복귀 (`CameraRestoreService` 신규 + ON/OFF 스위치)**
   - `AndroidManifest.xml`: `FOREGROUND_SERVICE` 권한 추가, `CameraRestoreService` (`exported=false`, `stopWithTask=false`).
   - `타이밍 설정` 다이얼로그에 **`360 카메라 후 분할 자동 복귀`** 스위치를 추가했습니다(기본 **ON**, SharedPreferences `camera_restore_enabled`). 분할 실행 시 스위치가 ON이고 ADB가 인증돼 있으면 `startForegroundService`로 감시를 시작합니다(채널 `camera_restore`, 알림 id `360`, 이름 `360 카메라 분할 복귀`).
   - `scheduleWithFixedDelay(1500ms)`마다 `dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity|ResumedActivity'`로 최상단을 확인하고, `com.byd.avc/`가 앞에 오면 `splitWasActive=true`를 기록합니다.
   - 카메라 종료(비카메라 2샘플 연속, 5초 쿨다운)가 감지되면 마지막 실행한 프리셋으로 순수 ADB 분할 엔진을 최대 3회 재실행(재시도 전 1600ms / 2600ms 대기)하고, 성공 후 비율을 verify → 실패 시 `am stack resize-docked-stack`으로 재적용합니다(800 / 1200 / 2500 / 5000ms 간격, 대기 중 카메라가 다시 열리면 중단).
   - 스위치를 끄고 저장하면 감시 서비스가 즉시 중지(`stopSelf()`)됩니다.
3. **단위 테스트 추가** — `V145FeaturesTest` 12개: 카메라 패키지(`com.byd.avc/`) 감지·최상단 패키지 추출, 복귀 상태 머신(2샘플 연속·5초 쿨다운·실패 후 재진입·비율 검증 중 카메라 재진입), `am stack list` 분할 활성 판정, 바로가기 intent/extras/data URI 파싱·라벨·삭제 브로드캐스트 요청 등(총 47개).
4. **버전**: `versionCode 10`, `versionName "1.4.5"`.

## v1.4.4 변경 — BydAutoSplit 1.2.0 순수 ADB 분할 엔진 이식

`BydAutoSplit 1.2.0` 정적 분석 결과의 핵심 ADB 분할 엔진을 이식해, **ADB 인증이 된 기기에서는 `▶ 실행`이 접근성 권한 없이 바로 동작**하도록 바꾼 버전입니다. UI 디자인·색상·앱 이름 `CarSplit`·아이콘·ReVanced 정렬·진단 로그·기존 debug 서명은 그대로이며 저장된 조합·ADB RSA 키도 보존됩니다.

1. **순수 ADB 분할 엔진이 `▶ 실행` 주 경로 (`MainActivity`, `AdbConnector`, `SplitCommands`)**
   - `AdbConnector.hasStoredKey() || PresetStore.isAdbVerified()` 이면 접근성 권한 복구를 기다리거나 `GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN`을 먼저 시도하지 않고 **바로 ADB 분할 엔진으로 실행**합니다. 접근성 서비스는 ADB 미인증 기기용 폴백으로만 유지됩니다.
   - `dumpsys activity activities` grep 결과로 대상 앱 task 의 `(taskId, windowingMode)` 를 확인하며 250ms × 12회 폴링합니다.
   - 왼쪽/위(primary, mode 3): task 가 없으면 `am start --user 0 --windowingMode 3 -n '<component>'`(`-f` 없음) + 폴링(실패 시 1회 재시도). 이미 전체화면 등으로 떠 있으면 **고스트 트릭** — `SplitGhostActivity` 를 `--windowingMode 3` 으로 띄워 분할 스택을 만든 뒤 `am stack move-task <taskId> <ghostStackId> true` + 폴링. 이미 mode == 3이면 즉시 통과.
   - 오른쪽/아래(secondary, mode 4): `am start --user 0 --windowingMode 4 -n '<component>'` + 폴링 → 실패 시 mode=4 스택으로 `am stack move-task` + 폴링 → 그래도 실패 시 1회 재시도.
2. **비율 직접 제어 (`SplitCommands`, `AdbConnector`)**
   - `am stack list` 에서 `Stack id=... bounds=[l,t][r,b]` 와 `mWindowingMode=split-screen-primary|secondary` 를 짝지어 읽어 좌우(X)/상하(Y) 방향을 자동 판별하고 목표 primary 사각형을 계산합니다(분할선 폭·높이 제외).
   - `am stack resize-docked-stack <l> <t> <r> <b> <l> <t> <r> <b>` 를 실행하고, 다시 `am stack list` 로 실제 비율이 목표 ±3% 이내인지 검증(실패 시 1회 재계산·재시도)합니다. `resize-docked-stack` 실패·파싱 실패·검증 실패 시 기존 `input swipe` 폴백을 실행합니다.
   - 진단 로그(`SplitDiagnostics`, 경로 `adb-shell`)에 단계별 명령 결과·스택 `bounds`·목표/검증 비율을 남기고, 실패 시 `am stack list` 원문 일부를 함께 저장합니다.
3. **`SplitGhostActivity` + `AndroidManifest.xml` 선언**: `exported=true`, `excludeFromRecents=true`, `launchMode=singleInstance`, `@android:style/Theme.Translucent.NoTitleBar`, `resizeableActivity=true`. `onResume()` 후 4500ms 뒤 스스로 `finish()`.
4. **ADB 단일 연결 캐시 + 빠른 타임아웃 (`AdbConnector`)**
   - `Dadb` 연결을 정적 캐시(락 + 단일 스레드 executor `carsplit-adb`)로 재사용하고, 연결 시도는 별도 스레드 `join(2500)`(2.5초 제한) + `echo ok` 프로브로 확인합니다. 연결 계열 오류 시 close 후 1회 자동 재시도합니다.
   - `isPortOpen()` 400ms TCP 프로브로 `authPending`(허용 팝업 대기) 여부를 빠르게 판별합니다.
5. **단위 테스트 추가**: `SplitAdbEngineTest` 18개 — 새 `am start --user 0 --windowingMode` 명령 형식, `TaskState` 파싱(분할 primary/secondary·전체화면·숫자 모드·유사 패키지명·ActivityRecord 매칭), 고스트 스택/모드 스택 id, `am stack list` bounds 파싱, `resize-docked-stack` 목표 Rect 계산·명령, ±3% `verifyRatio` 등(총 35개).

## v1.4.3 변경 — 앱 열자마자 접근성 자동 복구 · 분할 순서/비율 보정 · 진단 로그

BYD 씰(DiLink, Android 10) 실차 제보(2026-12-24)를 바탕으로 보강한 버전입니다. UI 디자인·색상·앱 이름 `CarSplit`·아이콘은 그대로이며 저장된 조합·ADB RSA 키도 보존됩니다.

1. **앱을 열면 접근성을 자동 복구 (`MainActivity.onResume`)**
   - `ADB 인증됨` 배지(또는 저장된 ADB 키)가 있는데 접근성 서비스가 꺼져 있으면, 버튼을 누르지 않아도 백그라운드에서 `AdbConnector.ensureEnabledQuietly()`를 자동 호출합니다.
   - 중복 실행 방지 플래그와 **15초 쿨다운**을 두고, 성공하면 `접근성 권한 켜짐` 상태로 복구되며 `접근성 권한을 자동으로 다시 켰습니다.` 토스트를 보여 줍니다.
2. **왼쪽/오른쪽 앱이 뒤바뀌거나 앱 선택창이 남는 문제 보완**
   - `SplitScreenService.launchApp()`: 오른쪽 앱은 `FLAG_ACTIVITY_CLEAR_TOP`을 빼고 `FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_LAUNCH_ADJACENT` + `ActivityOptions.makeBasic()`으로 보조 창에 띄웁니다.
   - `AdbConnector.executeSplitViaAdb()`: 실제 `wm size`·`dumpsys activity stacks`를 읽어 왼쪽 앱을 `--windowingMode 3` → 충분히 대기 → 오른쪽 앱을 `--windowingMode 4`로 실행한 뒤, 왼쪽 앱이 primary 스택에서 밀려났으면 다시 primary로 올리고, 오른쪽 앱이 secondary에 없으면(앱 선택창이 남으면) 다시 secondary로 실행하는 보정 단계를 넣었습니다.
3. **실제 분할선 위치에서 비율 맞추기 (`SplitCommands`)**
   - `parseDividerCenter()`가 `dumpsys window windows`의 `DockedStackDivider` 창(`mFrame`, 또는 `mDividerRect`)에서 실제 분할선 중심 좌표를 읽습니다. `parseWmSize()`는 `wm size` 결과(Override 우선)를 읽습니다.
   - 좌표를 읽으면 그 위치에서 목표 비율(`w * ratio / 100`)까지 `input swipe`/`dispatchGesture`를 쏘고, 못 읽으면 화면 중앙(50%)에서 출발합니다. 비율이 이미 목표 위치(±4px)면 스와이프를 생략하며, 기존처럼 50% 근처(±2%)일 때 건너뛰는 동작도 유지합니다.
4. **마지막 실행 진단 로그**
   - 마지막 실행의 실제 경로(`accessibility-service` / `adb-shell` / `intent-fallback`), 해상도(`wm size`), `am start` 결과, 감지된 분할선 좌표와 스와이프 후 좌표를 `SharedPreferences`(`last_split_diag`)에 저장합니다.
   - `타이밍 설정` 다이얼로그 맨 아래 `마지막 실행 진단 · 탭하여 복사` 칸에서 앞부분을 짧게 보고, 탭하면 전체 로그를 클립보드로 복사합니다.
5. **단위 테스트 추가**: `wm size` 파싱, `DockedStackDivider`/`mDividerRect` 분할선 파싱(숨김·방향 불일치 포함), 실제 분할선 출발 스와이프, 목표 좌표 클램프, `dumpsys activity stacks` 스택별 패키지 파싱, 밀려난 왼쪽·앱 선택창 보정 판단 등 8개 추가(총 17개).

## v1.4.2 변경 — 접근성 자동 복구 · ADB 셸 2분할 · ReVanced 우선

BYD DiLink 실차 테스트(2026-12-23)에서 **ADB 인증은 성공했지만 DiLink가 접근성 권한을 유지하지 못해** `접근성 권한 꺼짐`으로 돌아가고, `FallbackSplitLauncher`가 좌/우 순서를 잘못 잡는 문제가 확인됐습니다. UI 디자인·색상·앱 이름·아이콘과 저장 데이터(프리셋·ADB 키)는 그대로 두고 내부 동작만 보강했습니다.

1. **빠른 재연결 & 조용한 접근성 복구 (`AdbConnector.ensureEnabledQuietly`)**
   - `ADB 인증됨` 상태(또는 저장된 `adbkey` 존재)에서 `▶ 실행` 직전에 접근성이 꺼져 있으면, 90초 허용 팝업 대기 없이 **짧은 타임아웃(connect 2.5초 / socket 5초)**으로 `127.0.0.1:5555`에 재연결해 `settings put secure enabled_accessibility_services ...` + `settings put secure accessibility_enabled 1`을 조용히 다시 켭니다.
   - `enabled_accessibility_services`에 이미 우리 서비스가 들어 있는데도 시스템이 바인딩을 끊은 경우(DiLink가 흔히 이럼), **우리 서비스만 잠깐 빼고 250ms 뒤 다시 넣어 재바인딩**을 유도합니다(다른 접근성 서비스는 유지).
   - 첫 `ADB 연결 및 인증`에서 허용 직후 `SocketTimeoutException: Read timed out`이 나면 **1초 뒤 짧은 타임아웃으로 한 번 자동 재시도**합니다. 이미 키가 승인됐다면 그대로 통과합니다.
2. **ADB 셸 직접 2분할·비율 조절 폴백 (`AdbConnector.executeSplitViaAdb`, `SplitCommands`)**
   - `▶ 실행` 시 **접근성 서비스가 살아 있으면 `SplitScreenService`가 먼저 실행**됩니다.
   - 꺼져 있으면 조용히 다시 켜고 최대 2초까지 바인딩을 기다린 뒤, 그래도 **끝내 안 붙을 때만** ADB 셸로 직접 2분할을 시도합니다.
     - `am start -n <왼쪽> --windowingMode 3 -f 0x10000000` (분할 기본) → 대기 → `am start -n <오른쪽> --windowingMode 4 -f 0x10001000` (분할 보조 + LAUNCH_ADJACENT)
     - `--windowingMode`가 거부되면 일반 실행/`LAUNCH_ADJACENT` 플래그로 폴백합니다.
     - 비율 자동 드래그가 켜져 있고 50%와 2% 이상 차이 나면 `input swipe`로 분할선을 목표 비율까지 끕니다.
   - ADB까지 실패하면 기존 다중창 인텐트 폴백을 마지막 수단으로 씁니다.
   - `SplitScreenService.dragSplitter()`에 로그를 추가하고 화면 가장자리 8% 안쪽으로 목표를 제한하는 안전한 보간 드래그를 유지했습니다.
3. **ReVanced 앱 우선 처리 (`AppRepository`, `PresetStore`)**
   - 앱 선택 목록에서 **`app.revanced.android.apps.youtube.music`**, **`app.revanced.android.youtube`** (그 밖의 `app.revanced.*`)가 일반 `com.google.android.youtube` · `com.google.android.apps.youtube.music`보다 위에 표시됩니다.
   - 최초 설치 시 기본 샘플 프리셋은 ReVanced 유튜브뮤직이 설치돼 있으면 그것을 사용합니다. **이미 저장된 프리셋과 ADB RSA 키는 건드리지 않습니다.**
4. **단위 테스트 추가**: `app/src/test` (JUnit) — 접근성 서비스 목록 병합/제거, 셸 명령 빌더, ReVanced 우선 정렬 등 9개.

## v1.4.1 변경 — 앱 이름 `CarSplit` · 네온 분할 아이콘

- **앱 이름 통일**: 런처 라벨·앱 내부 제목을 `CarSplit`으로 변경(접근성 서비스 라벨 `CarSplit 화면 나누기`, 설명·안내 문구도 `CarSplit` 기준으로 정리). 패키지·클래스·리소스 ID·저장 키는 그대로입니다.
- **새 런처 아이콘**: 다크 네이비(`#0F1620`) 배경 + 네온 민트·시안 라인 지도/음악 분할 심볼.
  - 어댑티브 아이콘(`mipmap-anydpi-v26/ic_launcher.xml`·`ic_launcher_round.xml`): 단색 배경 `ic_launcher_background` + 투명 전경 `ic_launcher_foreground`(108dp 캔버스, 심볼이 중앙 66% 안전 영역 반경 30dp 안에 들어오도록 배치) → BYD DiLink 등 원형 마스킹 런처에서도 잘리지 않습니다.
  - 레거시 PNG: `mipmap-{mdpi..xxxhdpi}/ic_launcher.png`(48~192px)와 안티에일리어싱 원형 마스크를 적용한 `ic_launcher_round.png`.
  - 원형 미리보기: `downloads/carsplit-icon-4-circle-preview.png`(512×600).

## v1.4.0 변경 — 자체 ADB 연결 및 인증

노트북/PC 없이 차량 화면 안에서 **`ADB 연결 및 인증`** 버튼 하나만 눌러 접근성 권한을 켤 수 있습니다.

1. **앱 내장 ADB 클라이언트** (`dev.mobile:dadb:2.0.0`, Apache-2.0) — 기본 `127.0.0.1:5555` 루프백 ADB에 직접 접속
   - RSA 2048 키 페어를 `filesDir/adbkey` · `filesDir/adbkey.pub`에 영구 저장(첫 연결 때 생성)
   - 키가 처음이면 차량 화면에 **"USB 디버깅을 허용하시겠습니까?"** 팝업이 뜨고, **"항상 허용"**을 누르면 같은 연결로 인증이 끝납니다
   - 이후에는 저장된 키로 팝업 없이 자동 인증
2. **인증 성공 즉시 접근성 자동 활성화**
   - `settings get secure enabled_accessibility_services`로 기존 목록을 읽어 다른 서비스는 `:`로 이어붙여 보존
   - `settings put secure enabled_accessibility_services com.car.splitlauncher/com.car.splitlauncher.SplitScreenService`(+ 기존 목록)
   - `settings put secure accessibility_enabled 1`
   - 결과를 다시 읽어 반영 여부까지 확인
3. **상태 표시**: 성공하면 상태 카드가 즉시 `접근성 권한 켜짐` + 초록 배지 `ADB 인증됨`으로 바뀝니다(SharedPreferences `adb_verified`).
4. **실패 안내 다이얼로그**: 포트 닫힘·연결 시간 초과·인증 거부·허용 팝업 시간 초과·명령 거부 등 원인별 해결 안내와 함께 **차량 IP/포트 직접 입력칸**(기본 `127.0.0.1` · `5555`)을 매트 다크 톤으로 표시
5. `AndroidManifest.xml`에 `INTERNET` 권한 추가(루프백 TCP 소켓용). 기존 프리셋·타이밍 저장 키는 그대로 보존됩니다.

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
- **런처 아이콘**: `#0F1620` 배경 위 네온 민트·시안 라인 지도+음악 분할 심볼(`ic_launcher_background.xml`, `drawable-*/ic_launcher_foreground.png`, `mipmap-*/ic_launcher*.png`).
- **화면 구성**: 메인 화면은 헤더(앱 아이콘·타이틀·`+ 새 조합 추가`·`타이밍 설정`) + 콤팩트 1줄 상태 바 + **3열×2줄 그리드** 프리셋 카드(아이콘 합성 타일·조합 이름 2줄·앱 이름·`7:3 · 좌우` 배지·`▶ 실행`·`바로가기`·`편집`·`삭제`). 편집 화면은 세로(기본)와 가로(`layout-land`) 2단 구성을 모두 제공합니다.

## 주요 기능

1. **프리셋 목록 (MainActivity)**
   - 콤팩트 1줄 상태 바(상태 점·`접근성 켜짐`/`꺼짐`·`ADB 인증됨` 배지·`ADB 재연결`/`ADB 인증`·`설정 열기`/`권한 켜기`; 꺼짐·인증 대기 중에만 안내 문구 펼침)
   - 저장된 조합 카드: 앱 아이콘/이름, 조합 이름, 비율(예 `6:4`), 방향(좌우/상하), `실행`·`바로가기`·`편집`·`삭제` 버튼
   - `+ 새 조합 추가` 버튼
   - 기본 샘플: `네이버지도 + 유튜브뮤직` (6:4, 좌우)
   - 타이밍 설정: 분할화면 진입 대기(900ms), 두 번째 앱 실행 대기(1000ms), 비율 드래그 대기(900ms), 드래그 시간(350ms), 비율 자동 드래그 ON/OFF, `360 카메라 후 분할 자동 복귀` ON/OFF(기본 ON)
   - 앱 업데이트(타이밍 설정 맨 위): 현재 버전 표시, GitHub 토큰 입력란(선택), `업데이트 확인`, 진행 막대, `업데이트 다운로드 및 설치` → SHA-256 검증 후 설치 화면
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

1. GitHub Releases(`v1.4.7`)에서 `CarSplit-v1.4.7-dark.apk`를 내려받아 헤드유닛에 설치(출처를 알 수 없는 앱 설치 허용)
   - v1.0.0~v1.4.6과 같은 패키지·같은 debug 서명(SHA-256 `039c78a4…23441a`)이라 기존 앱 위에 덮어쓰기 설치가 가능합니다. 저장된 조합·ADB 키는 그대로 유지됩니다.
   - 이후 업데이트부터는 `타이밍 설정` → **앱 업데이트**에서 `업데이트 확인` → `업데이트 다운로드 및 설치`로 진행합니다(비공개 저장소이므로 이 화면의 GitHub 토큰 입력란에 `Contents: Read` Fine-grained PAT를 넣거나 저장소를 공개로 전환).
2. 앱 실행 → 상태 바 오른쪽 **`ADB 인증`**(또는 `ADB 재연결`) 누르기 → 차량 화면에 뜨는 "USB 디버깅을 허용하시겠습니까?" 팝업에서 **`항상 허용`** 누르기
   - 성공하면 상태 배지가 `접근성 권한 켜짐` · `ADB 인증됨`으로 바뀝니다.
   - 포트가 닫혀 있다는 안내가 나오면 차량 개발자 옵션에서 USB 디버깅을 켜거나, 안내 다이얼로그에서 차량 IP/포트를 직접 입력해 보세요. PC가 있으면 `adb tcpip 5555`를 한 번 실행하면 됩니다.
   - DiLink에서 접근성 메뉴가 열리지 않으면 기존 `권한 켜기` 경로의 `PC용 ADB 명령어 복사`를 사용해도 됩니다.
3. 프리셋 `실행`을 누르고, 기기에 맞게 `타이밍 설정`과 비율을 조절

## 빌드

로컬(Gradle 8.7 + JDK 17 + Android SDK 34):

```
gradle :app:testDebugUnitTest :app:assembleDebug --no-daemon
```
