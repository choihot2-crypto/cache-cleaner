# 원탭 캐시 정리 (One-Tap Cache Cleaner)

광고·트래커·네트워크 권한이 **전혀 없는** 개인용 안드로이드 네이티브 앱입니다.
설치된 앱들의 캐시 용량을 한눈에 보여 주고, **버튼 한 번으로 선택한 앱들의 ‘캐시 삭제’만** 차례로 눌러 줍니다.

- 패키지명: `com.modeline.cachecleaner`
- 지원 버전: Android 9.0 (API 28) 이상, `compileSdk / targetSdk = 34`
- UI: 순수 Android Views + Material Components (Material3 다크 테마, 한국어)
- 외부 라이브러리: `core-ktx`, `appcompat`, `material`, `recyclerview` 뿐 (광고 SDK 없음)
- 권한: `PACKAGE_USAGE_STATS`, `QUERY_ALL_PACKAGES`, 접근성 서비스(BIND) — **`INTERNET` 없음, `SYSTEM_ALERT_WINDOW` 없음**

## 주요 기능

### 1. 상단 권한 상태 카드 (2개)
| 카드 | 확인 내용 | 누르면 이동 |
|---|---|---|
| 사용정보 접근 허용 | `PACKAGE_USAGE_STATS` (앱별 캐시 크기 읽기) | `Settings.ACTION_USAGE_ACCESS_SETTINGS` |
| 접근성 서비스 | `CleanerAccessibilityService` 켜짐 여부 | `Settings.ACTION_ACCESSIBILITY_SETTINGS` |

각 카드에 `허용됨/필요`, `켜짐/꺼짐` 배지가 표시되고, 허용되지 않았으면 카드를 눌러 바로 설정으로 이동합니다.

### 2. 앱별 캐시 스캔 & 목록
- `StorageStatsManager.queryStatsForPackage(uuid, packageName, userHandle)` 로 앱별 `cacheBytes` 를 읽습니다 (백그라운드 스레드, 진행률 `스캔 중… 120 / 356` 표시).
- **총 확보 가능 캐시** 용량을 상단에 크게 표시 (`1.24 GB` 등, 선택한 앱 기준).
- 캐시가 큰 순서로 정렬. 앱 아이콘 · 앱 이름 · 패키지명 · 캐시 용량 · 체크박스 표시.
- 필터 토글: **시스템 앱 숨기기** (기본 ON), **1MB 이상만 보기** (기본 ON) — `SharedPreferences` 에 기억.
- **전체 선택 / 선택 해제** 토글, **다시 스캔** 버튼.
- 앱 행을 누르면 그 앱의 **앱 정보 화면**(`ACTION_APPLICATION_DETAILS_SETTINGS`)으로 바로 이동합니다.
- 회전을 고정하지 않아 태블릿 가로/세로 모두에서 동작합니다.

### 3. 원탭 전체 캐시 삭제 엔진 (`CleanQueue` + `CleanerAccessibilityService`)
1. 하단 **원탭 캐시 삭제 · N개 앱 (X MB)** 버튼을 누르면 큐가 시작됩니다.
2. 앱마다 자동으로:
   - **앱 정보 화면** → `저장공간` / `저장용량` / `저장공간 및 캐시` / `저장공간 및 데이터` / `저장 공간` / `Storage` / `Storage & cache` / `Storage usage` / `Storage and cache` 메뉴를 찾아 클릭 (안 보이면 리스트를 **한 번** 스크롤 후 재시도)
   - **저장공간 화면** → **활성화된(`isEnabled`)** `캐시 삭제` / `캐시 지우기` / `캐시 비우기` / `Clear cache` 버튼만 클릭
   - 버튼이 이미 비활성이면 “이미 비어 있음”으로 보고 다음 앱으로
   - 클릭 직후 버튼이 비활성화되면 “정리 완료”로 확정하고 뒤로가기로 메인 화면까지 복귀
3. 앱당 제한 시간 **약 4.8초**를 넘기면 안전하게 설정 화면을 빠져나와 그 앱은 건너뜁니다.
4. 메인 화면으로 돌아오면 **`정리 완료: X개 앱 · 다시 스캔 중...`** → 재스캔이 끝나면 **`정리 완료: X개 앱 · 412 MB 확보`** 와 상세(정리됨 / 이미 비어 있음 / 건너뜀)를 보여 줍니다.
5. 진행 카드의 **중지** 버튼으로 언제든 멈출 수 있고, **정리 도중 설정 화면에서 직접 뒤로 나와 앱으로 돌아오면 자동으로 중단**됩니다.

## 안전 가드 (데이터 손실 방지)

`CleanerAccessibilityService` 는 **화이트리스트에 정확히 걸리는 문구만** 누릅니다. 블랙리스트는 화이트리스트보다 우선합니다.

| 단계 | 허용 문구 (화이트리스트) | 절대 금지 (블랙리스트) |
|---|---|---|
| 1단계 · 저장공간 메뉴 | `저장공간`, `저장용량`, `저장공간 및 캐시`, `저장공간 및 데이터`, `저장 공간`, `Storage`, `Storage & cache`, `Storage usage`, `Storage and cache` | `삭제`, `지우기`, `비우기`, `초기화`, `제거`, `강제`, `clear`, `delete`, `uninstall`, `reset`, `erase`, `force` 가 포함된 문구 |
| 2단계 · 캐시 삭제 버튼 | `캐시 삭제`, `캐시 지우기`, `캐시 비우기`, `Clear cache` (공백 제거·소문자 비교) | `데이터`, `data`, `저장공간`, `저장용량`, `storage`, `모두`, `전체`, `초기화`, `reset`, `factory`, `uninstall`, `remove`, `delete`, `제거`, `기본값`, `앱삭제` 중 하나라도 포함 |

추가 가드:
- **문구 길이 24자 제한** — “캐시를 삭제하면…” 같은 긴 안내 문장을 버튼으로 오인하지 않습니다.
- **`isEnabled` 확인** — 비활성(회색) 버튼은 누르지 않습니다.
- **설정 패키지 한정** — `com.android.settings`, `com.samsung.android.settings` 화면에서만 동작합니다(접근성 설정의 `packageNames` + 코드 이중 확인).
- **큐가 RUNNING 일 때만 동작** — 평소에는 접근성 이벤트가 와도 즉시 return 하며 아무것도 하지 않습니다.
- **뒤로가기 전 확인** — 현재 최상단 화면이 설정 패키지일 때만 `GLOBAL_ACTION_BACK` 을 보냅니다.
- 앱 데이터 삭제·저장공간 삭제·초기화 버튼은 어떤 경로로도 누를 수 없습니다. (이 앱이 지우는 것은 시스템 설정의 ‘캐시 삭제’ 버튼을 누르는 것뿐입니다.)

## 프로젝트 구조

```
cache-cleaner/
├── .github/workflows/build-apk.yml        # GitHub Actions: assembleDebug → Artifact 업로드
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── .gitignore
├── README.md
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/modeline/cachecleaner/
        │   ├── MainActivity.kt                 # 메인 화면 (권한 카드·목록·필터·진행/결과·큐 시작/중지)
        │   ├── CacheScanner.kt                 # AppCache 데이터 + StorageStatsManager 스캔(백그라운드)
        │   ├── CacheAdapter.kt                 # RecyclerView 어댑터 (아이콘·이름·패키지·용량·체크박스)
        │   ├── CleanQueue.kt                   # 정리 작업 큐 싱글톤 (Status/Outcome/Snapshot/Listener)
        │   ├── CleanerAccessibilityService.kt  # 원탭 캐시 삭제 엔진 (화이트/블랙리스트 가드 포함)
        │   ├── Format.kt                       # 용량 포맷 (1.24 GB / 23.5 MB / 812 KB)
        │   └── Prefs.kt                        # 필터 토글 저장
        └── res/
            ├── layout/activity_main.xml, item_app_cache.xml
            ├── drawable/bg_status_ok.xml, bg_status_warn.xml, ic_clean.xml, ic_launcher_foreground.xml
            ├── mipmap-anydpi-v26/ic_launcher.xml, ic_launcher_round.xml
            ├── values/strings.xml, colors.xml, themes.xml
            └── xml/accessibility_service_config.xml
```

## 빌드 방법

### 1) GitHub Actions (자동)
`main` 브랜치에 push 하거나 Actions 탭에서 **Build Debug APK** 를 수동 실행(`workflow_dispatch`)하면 됩니다.

- JDK 17 + `gradle/actions/setup-gradle@v4` (`gradle-version: '8.9'`) 로 Gradle 8.9 설치 후
  `gradle assembleDebug --no-daemon --stacktrace` 실행 → `app/build/outputs/apk/debug/app-debug.apk`
- 결과물은 Artifact **`cache-cleaner-apk`** 로 업로드 (Actions 실행 페이지 하단 → Artifacts → 다운로드 후 압축 해제하면 APK)
- `actions/upload-artifact@v4` 만 사용하므로 별도 권한 이슈가 없습니다.

### 2) 로컬 빌드
```bash
# JDK 17, Gradle 8.9 필요 (Android SDK Platform 34 / Build-Tools 설치)
gradle assembleDebug
# 산출물: app/build/outputs/apk/debug/app-debug.apk
```
> 이 저장소에는 바이너리 `gradle-wrapper.jar` 가 포함되어 있지 않습니다.
> 필요하면 로컬에서 `gradle wrapper --gradle-version 8.9` 로 래퍼를 생성하세요.

### 버전 조합 (직전 `assistive-touch` 프로젝트와 동일)
| 항목 | 버전 |
|---|---|
| AGP | 8.6.1 |
| Kotlin | 1.9.24 |
| Gradle | 8.9 |
| JDK | 17 |
| androidx.core:core-ktx | 1.13.1 |
| androidx.appcompat:appcompat | 1.7.0 |
| com.google.android.material:material | 1.12.0 |
| androidx.recyclerview:recyclerview | 1.3.2 |

## 설치 및 사용 순서

1. `app-debug.apk` 를 태블릿/폰에 설치합니다. (출처를 알 수 없는 앱 설치 허용 필요)
2. 앱을 엽니다. 상단의 **사용정보 접근 허용** 카드를 누릅니다 → 설정의 **사용정보 접근** 목록에서 **원탭 캐시 정리** 를 켭니다.
3. **접근성 서비스** 카드를 누릅니다 → **설치된 앱**(또는 **다운로드한 서비스**) → **원탭 캐시 정리** → **사용** 을 켭니다.
4. 목록이 스캔되면 **총 확보 가능 캐시** 와 앱별 캐시가 표시됩니다. 필요 없는 앱은 체크를 풀 수 있습니다.
5. 하단의 **원탭 캐시 삭제 · N개 앱 (X MB)** 를 누르면 앱마다 ‘저장공간 → 캐시 삭제’를 자동으로 누르고 돌아옵니다.
6. 결과 카드에서 **정리 완료: N개 앱 · X MB 확보** 를 확인합니다.

### Android 13+ “제한된 설정” 허용 (사이드로드 앱의 접근성 서비스)
Android 13 이상에서는 스토어 밖에서 설치한 앱이 접근성 서비스를 켤 수 없도록 막혀 있을 때가 있습니다.
이때는 다음 순서로 허용합니다.

1. 설정 → **앱** → **원탭 캐시 정리** → 오른쪽 위 **⋮** (더보기) → **제한된 설정 허용** (Allow restricted settings)
2. 그다음 **접근성 → 설치된 앱 → 원탭 캐시 정리** 를 켭니다.

> 제조사(레노버·삼성 등)에 따라 메뉴 이름이 조금 다를 수 있습니다(예: ‘설치된 서비스’, ‘앱 정보’).

## 권한 설명

| 권한 | 용도 |
|---|---|
| `PACKAGE_USAGE_STATS` (사용정보 접근) | `StorageStatsManager.queryStatsForPackage()` 로 **앱별 캐시 크기(읽기 전용)** 를 조회 |
| `QUERY_ALL_PACKAGES` | Android 11+ 에서 설치된 모든 앱 목록 조회 |
| 접근성 서비스 (`BIND_ACCESSIBILITY_SERVICE`) | 설정 화면에서 ‘저장공간’ → **활성화된 ‘캐시 삭제’ 버튼만** 누르기 (`canRetrieveWindowContent=true`, `packageNames` 는 설정 앱과 이 앱으로 한정) |

**넣지 않은 권한**
- `INTERNET` / `ACCESS_NETWORK_STATE` — 없음. 완전 오프라인, 광고·분석·트래커 0개
- `SYSTEM_ALERT_WINDOW` — 없음. 화면 위에 오버레이를 띄우지 않습니다(어시스티브 터치에서 오버레이가 접근성 버튼을 가리던 문제 재발 방지).

## 알려진 제한

- 기기 제조사의 설정 화면 문구·구조가 다르면 해당 앱은 `건너뜀(시간 초과/화면 미지원)` 으로 처리되고 다음 앱으로 넘어갑니다.
- 앱당 제한 시간은 약 4.8초이며, 느린 기기에서는 일부 앱이 시간 초과로 건너뛰어질 수 있습니다.
- 정리 도중 **설정 화면에서 직접 뒤로 나오거나**, **중지** 를 누르면 남은 앱은 처리하지 않습니다.
- 정리 도중 홈 버튼을 누르면 큐가 대기 상태로 남고, 앱으로 돌아왔을 때 이어서 진행됩니다(진행 카드의 **중지** 로 멈출 수 있음).
- 이 앱은 ‘캐시’만 다룹니다. 앱 데이터·저장공간 삭제·초기화는 어떤 경우에도 실행하지 않습니다.

## 미검증 항목

- 이 제작 환경에는 JDK / Android SDK 가 없어 **Gradle 실제 빌드(`assembleDebug`)와 기기 실행은 미검증** 입니다.
- 정적으로 점검한 항목: 모든 XML 파일 파싱, 레이아웃 ID ↔ `findViewById` 대응, `R.string/color/drawable/layout/style/xml/mipmap` 참조 정합성, 매니페스트 권한 목록(인터넷·오버레이 권한 없음 확인), Kotlin 파일의 중괄호/괄호 균형과 패키지·임포트.
- 첫 빌드는 GitHub Actions 의 `Build Debug APK` 워크플로에서 확인하세요.
