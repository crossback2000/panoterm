# PanoTerm

**한국어** | [English](README.en.md)

> AI 코딩 에이전트 운영을 위한 Android SSH 클라이언트: Tailscale 내장, 네이티브 터미널, 로컬 전용 데이터

| 항목 | 내용 |
|---|---|
| 지원 플랫폼 | Android 12 (API 31) 이상, arm64-v8a |
| UI 언어 | 한국어, 영어 |
| 라이선스 | [MIT](LICENSE) |
| 배포 채널 | [GitHub Releases](../../releases) (서명된 APK, 앱 내 자동 업데이트) |
| 관련 문서 | [설계 문서](DESIGN.md) · [보안 정책](SECURITY.md) · [서드파티 고지](THIRD_PARTY_NOTICES.md) |

---

## 목차

1. [개요](#1-개요)
2. [시스템 요구 사항](#2-시스템-요구-사항)
3. [주요 기능](#3-주요-기능)
4. [아키텍처](#4-아키텍처)
5. [보안 및 개인정보 보호](#5-보안-및-개인정보-보호)
6. [설치 및 초기 설정](#6-설치-및-초기-설정)
7. [서버 구성 권장 사항](#7-서버-구성-권장-사항)
8. [키보드 및 단축키](#8-키보드-및-단축키)
9. [업데이트 정책](#9-업데이트-정책)
10. [개발자 가이드](#10-개발자-가이드)
11. [CI/CD 및 릴리스 관리](#11-cicd-및-릴리스-관리)
12. [프로젝트 구조](#12-프로젝트-구조)
13. [알려진 제약 사항](#13-알려진-제약-사항)
14. [지원 정책](#14-지원-정책)
15. [라이선스 및 상표](#15-라이선스-및-상표)

---

## 1. 개요

PanoTerm은 Claude Code 같은 AI 코딩 에이전트를 휴대폰에서 운영하기 위한 Android용 SSH 클라이언트입니다. Tailscale 네트워크를 앱에 내장해 별도 VPN 없이 tailnet의 서버에 접속하고, 표나 긴 로그처럼 넓은 터미널 출력을 휴대폰 화면에서 읽을 수 있도록 설계되었습니다.

### 핵심 가치

| 영역 | 제공 내용 |
|---|---|
| **가독성** | 핀치 줌으로 글자 크기와 열 수를 조절하고, D2Coding 글꼴로 한글이 섞인 표도 열을 맞춰 표시 |
| **연결성** | Tailscale 내장(VPN 슬롯 미사용), tmux 자동 연결, keepalive와 자동 재연결 |
| **에이전트 운영** | 선택지 버튼, 작업 상태 탭, 작업 끝남 알림, 알림에서 바로 응답, 프롬프트 작성기, 자동완성 |
| **보안** | Android Keystore·StrongBox 키 보관, 호스트 키 검증(TOFU), 서명·해시 검증 업데이트 |
| **개인정보 보호** | 계정, 광고, 결제, 클라우드 동기화, 사용 통계 수집 없음. 모든 데이터는 기기에만 저장 |

---

## 2. 시스템 요구 사항

| 구분 | 요구 사항 |
|---|---|
| 클라이언트 OS | Android 12 (API 31) 이상 |
| CPU 아키텍처 | arm64-v8a (32비트 기기 미지원) |
| 네트워크 | Tailscale tailnet 또는 직접 접근 가능한 SSH 서버(공인 IP, 같은 LAN) |
| 서버 | OpenSSH 호환 SSH 서버. tmux 권장(없으면 설치를 안내) |
| 앱별 언어 선택 | Android 13 이상 (Android 12는 기기 언어를 따름) |
| 권장 주변기기 | 블루투스 하드웨어 키보드 (Logitech K380 기준으로 검증) |

---

## 3. 주요 기능

### 3.1 화면 가독성

| 기능 | 설명 |
|---|---|
| **글자 크기 조절** | 두 손가락으로 벌리거나 오므리면 글자 크기가 5~32 사이에서 바뀌고, 화면 폭에 들어가는 열 수도 함께 바뀝니다. 크기는 호스트별로 저장됩니다. 넓은 표나 명령 출력은 가로 화면에서 더 많은 열로 볼 수 있습니다. |
| **출력에서 찾기** (`🔍`) | 지나간 출력에서 글자를 찾아 그 위치로 이동합니다(▲ 이전, ▼ 다음). tmux 안에서는 tmux 복사 모드 검색으로 tmux 기록 전체를 찾습니다. 소문자로만 쓰면 대소문자를 가리지 않습니다. |
| **D2Coding 글꼴 내장** | 한글이 정확히 영문 두 칸 폭이라 한글이 섞인 표도 열이 어긋나지 않습니다. |
| **네이티브 터미널** | Kotlin으로 구현한 터미널 에뮬레이터가 화면을 Canvas로 직접 그립니다. 화면 해석은 xterm.js 6.0.0과 같으며, 대량 출력에도 화면이 멈추지 않습니다. 상자 문자는 글꼴 대신 도형으로 그려 선이 끊기지 않으며, 픽셀 단위 관성 스크롤을 지원합니다. |

### 3.2 AI 에이전트 작업 흐름

- **선택지 버튼**: Claude Code가 권한을 묻거나(“Do you want to proceed?”) 임의의 질문을 선택지로 물으면 터미널 아래에 번호 버튼(1 / 2 / 3 … / Esc) 바를 띄워, 키보드 없이 탭 한 번으로 답합니다. 여러 개를 고르는 질문은 번호 버튼으로 체크를 바꾸고 **다음 →** 으로 제출 단계로 넘어갑니다. 설정에서 끌 수 있습니다.
- **작업 상태 탭**: 세션과 tmux 창마다 작업 중(파랑), 입력·승인 대기(주황), 쉬는 중(초록)을 보여주고, 탭하면 바로 전환합니다.
- **알림**: 다른 앱을 보는 동안 에이전트가 입력을 기다리면 Android 알림을 보냅니다(Claude Code hook, 터미널 벨, 화면의 선택지).
- **작업 끝남 알림**: Claude가 15초 넘게 하던 작업을 마치면 알림을 보냅니다. Claude의 작업 표시(스피너, "esc to interrupt")를 화면에서 읽어 판단하므로 서버에 hook을 설치하지 않아도 됩니다. 승인 대기나 hook 알림이 이미 왔으면 중복해서 보내지 않습니다.
- **알림에서 답하기**: 선택지가 떠 있으면 알림의 버튼(1 / 2 / 3 또는 Esc)으로 바로 고르고, 그 밖에는 알림의 답장 칸으로 프롬프트를 보냅니다. 여러 개를 고르는 질문은 앱에서 답합니다. 기기 잠금이 풀린 상태에서만 동작하고, 알림 뒤에 화면이 바뀌었으면 보내지 않습니다.
- **포커스 보고**: 터미널이 화면에 보이고 앱이 앞에 있으면 실행 중인 프로그램에 포커스 상태를 바로 알립니다.
- **프롬프트 작성** (`✎`): 긴 프롬프트를 일반 입력칸에서 여러 줄로 쓰고 고친 뒤 한 번에 보냅니다. 보내지 않은 글은 호스트별 초안으로 남고, 보낸 프롬프트는 최근 기록(30개)에서 다시 쓸 수 있습니다.
- **자동완성**: Claude 입력창의 `/` 명령, 사용자 명령(`~/.claude/commands`), 스킬, `@` 파일, 셸의 `cd` 경로를 추천합니다. 서버 조회는 별도 SSH 채널로 처리해서 터미널 입력에 섞이지 않습니다.
- **똑똑한 선택**: Claude 입력창을 길게 누르면 입력한 내용 전체가 선택되고, `❯`와 화면 폭 때문에 생긴 줄바꿈은 빼고 복사합니다. 출력에서는 단어를 선택한 뒤 툴바에서 **문장 → 문단 → 답변 → 모두**로 범위를 넓힐 수 있고, 답변은 `●`/`⎿` 표시와 들여쓰기를 뺀 내용만 복사합니다. 선택 양 끝의 **핸들**로 시작과 끝을 따로 옮기며, 끄는 동안 돋보기가 경계를 확대해 보여줍니다. 화면 위아래 끝으로 끌면 자동으로 스크롤되고, 좌우 끝으로 끌면 그 줄의 첫·마지막 칸까지 선택됩니다.
- **명령 모음** (`⚡`): `/compact`, `/clear`, `claude --continue` 같은 명령을 탭 한 번으로 보냅니다. 설정 → 명령 모음 편집에서 명령을 추가·수정·삭제하고 순서를 바꿉니다.
- **작업 중 대기열 보내기** (`^X`): Claude가 작업하는 동안 Enter로 보내면 작업을 멈추고 보냅니다. 메시지를 쓰고 `^X` → Enter를 누르면 작업을 끊지 않고 지금 단계가 끝난 뒤 보내도록 대기열에 넣습니다. `^X`는 화면 키 줄에 추가해서 씁니다.
- **파일 탐색기** (`📁`): 터미널이 있는 폴더에서 SFTP 탐색기가 열립니다. 구문 강조 뷰어와 간단한 편집기를 제공하며, 서버에서 파일이 바뀌면 덮어쓰기 전에 확인합니다. 저장은 원자적 교체로 처리하고, `.env` 값은 가린 채로 엽니다. 파일을 길게 누르면 **휴대폰에 저장**할 수 있습니다.
- **이미지·파일 전달** (`🖼`, `📎`): 사진이나 아무 파일(PDF, 로그, zip 등)을 여러 개 한 번에 서버의 `~/.cache/panoterm/`에 올리고 그 경로를 프롬프트에 넣습니다. 크기 제한 없이 나눠 보내며, 진행 막대에서 취소할 수 있습니다. 올린 파일은 7일 뒤 지워집니다.
- **공유 메뉴로 보내기**: 갤러리, 파일 앱, 브라우저에서 "공유 → PanoTerm"을 고르면 열린 세션에 올리고 경로를 넣습니다(글은 그대로 붙여 넣음).
- **포트 포워딩 미리보기**: 서버의 개발 서버(예: `localhost:3000`)를 휴대폰 브라우저로 엽니다. 열려 있는 SSH 연결로 전달하므로 Tailscale로 접속한 서버에서도 동작하며, 서버의 `sshd_config`에서 `AllowTcpForwarding`이 꺼져 있으면 쓸 수 없습니다. 30분 동안 쓰지 않으면 자동으로 닫힙니다.

### 3.3 연결 및 세션 유지

- **Tailscale 내장** (tsnet, userspace): Android VPN 슬롯을 쓰지 않아 다른 VPN과 함께 쓸 수 있습니다. 로그인하면 tailnet 기기 목록에서 바로 호스트를 추가할 수 있습니다.
- **직접 연결**: 호스트 편집에서 "Tailscale(tailnet)로 연결"을 끄면 공인 IP나 같은 Wi-Fi의 서버에 Tailscale 없이 접속합니다. 호스트 키 확인과 인증 방식은 똑같이 적용됩니다.
- **tmux 자동 연결**: 접속하면 지정한 tmux 세션에 붙습니다. tmux는 로그인 세션과 분리해 띄우므로, 서버가 로그아웃할 때 사용자 프로세스를 정리하도록 설정되어 있어도(`KillUserProcesses=yes`) 작업이 유지됩니다. 서버에 tmux가 없으면 패키지 관리자(apt, dnf, yum, pacman, zypper, apk, brew, pkg)를 찾아 설치를 돕습니다.
- **연결 유지와 자동 재연결**: 15초마다 연결을 확인하고, 연속 3번 응답이 없을 때만 끊긴 것으로 판단합니다(OpenSSH `ServerAliveCountMax`와 같은 방식). 네트워크가 바뀌거나 끊기면 지수 백오프로 다시 연결하고, 로그인이 거부된 경우에는 계정 잠금을 막기 위해 재시도하지 않습니다.
- **백그라운드 유지**: 세션이 열려 있는 동안만 포그라운드 서비스와 wake lock을 유지합니다.
- **홈 화면 바로가기**: 자주 쓰는 호스트를 홈 화면에 둘 수 있습니다.

### 3.4 입력

- 휴대폰 키보드가 일반 입력칸과 똑같이 글자를 조합하고, 확정된 글자만 서버로 보냅니다. 삼성 키보드, Gboard, 천지인, 일본어 입력이 같은 규칙으로 동작합니다.
- 블루투스 하드웨어 키보드의 단축키, CapsLock→Ctrl, 볼륨 키→Ctrl을 지원합니다. 하드웨어 Esc는 항상 터미널로 가며 세션을 나가지 않습니다.
- 마우스·터치패드 휠로 스크롤백을 움직입니다(한 칸에 3줄). tmux `mouse on`이나 vim처럼 마우스 모드를 켠 프로그램에는 휠 이벤트를 그대로 전달하고, `less`·`man`·`git log`처럼 스크롤백이 없는 전체 화면 프로그램에는 ↑/↓ 키를 보냅니다.
- tmux 안에서는 손가락으로 쓸어 올리면 tmux 기록이 스크롤됩니다(복사 모드). 이 상태에서 입력하면 복사 모드를 자동으로 끝내고 입력이 그대로 전달됩니다. 마우스를 직접 다루는 프로그램(Claude Code 전체 화면 모드 등)은 스스로 스크롤합니다.

### 3.5 화면 테마

- 설정 → 테마에서 시스템 설정 따르기, 다크(기본), 라이트를 고릅니다. 앱 화면과 터미널 색이 함께 바뀝니다.
- 라이트 터미널은 흰 배경에서 읽히도록 조정한 16색(GitHub Light 기준)을 씁니다. 프로그램이 배경색을 물으면(OSC 11) 현재 테마의 색으로 답합니다.
- Claude Code는 자체 색 설정이 있으므로 Claude 안에서 `/theme`로 맞춥니다.
- 상태바와 내비게이션 바 아이콘 색도 시스템이 아닌 앱 테마를 따릅니다.

### 3.6 화면 구성 편집

세 편집 화면이 같은 구성(카드 묶음, ≡ 손잡이를 끌어 순서 바꾸기)을 씁니다.

| 편집 화면 | 여는 곳 | 내용 |
|---|---|---|
| 화면 키 줄 | 설정 → 화면 키 줄 편집 | 실제 키 줄 미리보기. 추가할 수 있는 키를 Claude Code·제어·이동·편집·기호로 묶고, 키마다 설명을 보여줍니다. ⏎ Enter는 항상 오른쪽 끝에 고정됩니다. |
| 터미널 상단 아이콘 | 설정 → 터미널 상단 아이콘 편집, 터미널 ⋮ 메뉴 | 실제 상단바 미리보기. 체크한 아이콘은 상단바에, 나머지는 ⋮ 메뉴에 들어갑니다. 화면이 좁으면 4~5개가 알맞습니다. |
| 명령 모음 | 설정 → 명령 모음 편집 | 명령을 누르면 이름·보낼 내용·보낸 뒤 Enter 여부를 고치거나 지웁니다. |

기본값으로 되돌리기 전에는 확인을 받습니다.

---

## 4. 아키텍처

```
┌──────────────────────────────────────────────────────────────┐
│ Android 앱 (Kotlin, Jetpack Compose)                          │
│  ├─ UI · 키 입력(ImeMirror) · 알림 · 포그라운드 서비스        │
│  ├─ 터미널: Kotlin 에뮬레이터(xterm.js 6 포팅) + Canvas 렌더링│
│  └─ 키 저장소: Android Keystore (StrongBox / TEE)             │
│                    ↕ JNI (gomobile bind)                      │
│ Go 코어 (core.aar)                                            │
│  ├─ tsnet           Tailscale 내장 (userspace 네트워킹)       │
│  ├─ x/crypto/ssh    SSH 세션, PTY, keepalive, 포트 포워딩     │
│  └─ pkg/sftp        파일 탐색기, 업로드·다운로드, 원자적 저장 │
└──────────────────────────────────────────────────────────────┘
```

UI와 터미널은 전부 Kotlin 네이티브 코드이고, 네트워크와 SSH는 Go 코어가 맡습니다. 설계 결정과 근거는 [DESIGN.md](DESIGN.md)에 정리되어 있습니다.

---

## 5. 보안 및 개인정보 보호

| 영역 | 구현 |
|---|---|
| 인증 | SSH 공개키 인증(권장)과 비밀번호 인증을 지원합니다. 비밀번호는 `password`와 `keyboard-interactive` 방식으로 보내고, 틀린 비밀번호는 다시 보내지 않습니다. |
| 개인키·비밀번호 보관 | Ed25519 키와 호스트 비밀번호는 Android Keystore의 AES-GCM 키로 암호화해 앱 저장소에 둡니다. |
| 하드웨어 키 | 선택 시 StrongBox(없으면 TEE)에서 EC P-256 키를 만들며, 키가 칩 밖으로 나오지 않습니다. "쓸 때마다 지문 확인"을 켜면 생체 인증 없이는 서명하지 않습니다. |
| 서버 확인 | 처음 접속할 때 호스트 키 지문을 확인하고(TOFU), 키가 바뀌면 이전·새 지문을 함께 보여주며 두 번 눌러야 교체합니다. |
| 앱 잠금 | 앱을 열 때와 새 세션을 열 때 생체 인증을 요구할 수 있습니다. |
| 화면 보호 | 설정에서 켜면 스크린샷, 화면 녹화, 최근 앱 미리보기를 막습니다. |
| 암호 알고리즘 | 키 교환은 양자내성 하이브리드(ML-KEM-768+X25519)를 우선하고, 256비트 암호(AES-256-GCM, ChaCha20-Poly1305)와 SHA-2 MAC·서명만 씁니다. 오래된 서버는 호스트별 "구형 서버 호환"으로 접속할 수 있습니다. |
| 백업 | 내보낸 파일은 Argon2id(256 MiB) + AES-256-GCM으로 암호화합니다. 저장한 호스트 비밀번호는 포함되고, 하드웨어 키는 포함되지 않습니다. |
| 업데이트 무결성 | 받은 APK의 서명 인증서가 설치된 앱과 같고 SHA-256 해시가 릴리스 정보와 일치할 때만 설치합니다. |
| 클립보드·링크 | 서버→휴대폰 클립보드 복사(OSC 52)는 기본으로 꺼져 있습니다. OSC 8 링크는 실제 주소를 보여주고 확인을 받습니다. 복사한 내용은 민감한 내용으로 표시되고, 바로 실행될 여러 줄 붙여넣기는 확인을 받습니다. |
| 데이터 수집 | 사용 통계와 원격 전송이 없습니다. 외부 통신은 업데이트 확인(GitHub API)뿐이며 설정에서 끌 수 있습니다. |
| 공급망 | CI의 Actions는 커밋 SHA로 고정하고, Gradle wrapper는 공식 배포본인지 검증합니다. 의존성 업데이트는 Dependabot이 제안합니다. |

보안 취약점은 공개 이슈 대신 [보안 정책](SECURITY.md)에 따라 비공개로 제보해 주세요.

---

## 6. 설치 및 초기 설정

1. [Releases](../../releases)에서 최신 `PanoTerm-x.y.z.apk`를 받아 설치합니다. "출처를 알 수 없는 앱" 허용이 필요합니다.
2. 앱에서 **Tailscale 로그인**을 눌러 브라우저에서 승인합니다. Tailscale 없이 직접 접속만 쓴다면 건너뛰어도 됩니다.
3. **SSH 키**에서 키를 만들고, 공개키를 서버의 `~/.ssh/authorized_keys`에 추가합니다. 비밀번호로만 접속하려면 이 단계를 건너뛰세요.
4. tailnet 기기 목록에서 기기의 **+**를 누르거나 **호스트 추가** 버튼으로 주소를 직접 넣고, 사용자와 로그인 방식(SSH 키 또는 비밀번호)을 지정해 저장합니다.
5. 처음 접속할 때 서버 호스트 키 지문을 확인합니다.

**언어 설정**: 기기 언어가 한국어면 한국어, 그 밖에는 영어로 표시됩니다. Android 13 이상에서는 **설정 → 언어** 또는 기기 설정의 앱별 언어에서 바꿀 수 있습니다.

**기기 이전**: 설정 → 백업 → 내보내기로 호스트, 키, 서버 지문, 명령 목록을 암호화된 파일 하나로 저장하고, 새 기기에서 가져오기 하면 됩니다.

---

## 7. 서버 구성 권장 사항

### 7.1 tmux

`~/.tmux.conf`:

```
set -g mouse on
set -g extended-keys on          # Shift+Enter 같은 확장 키 전달
set -g set-clipboard on          # 서버에서 복사한 내용을 휴대폰 클립보드로 (앱 설정도 켜야 함)
set -g allow-passthrough on      # 알림 시퀀스가 tmux를 통과하도록
set -g history-limit 50000
set -ga update-environment MOBILE_TERM
```

tmux는 표준 경로 외에 Homebrew(`/opt/homebrew/bin`), linuxbrew, `~/.local/bin`, nix 경로에서도 찾습니다. 찾지 못하면 일반 셸로 접속하고, 화면 위 경고의 **tmux 설치** 버튼으로 설치할 수 있습니다. Windows 서버는 WSL 안에서 tmux를 실행하세요.

### 7.2 Claude Code

앱으로 접속하면 `MOBILE_TERM=1` 환경 변수가 설정됩니다. `~/.claude/CLAUDE.md`에 아래 내용을 넣으면 모바일에서는 좁은 형식으로 답하게 할 수 있습니다.

```
- If the environment variable MOBILE_TERM is set, I'm on a phone: avoid wide tables,
  prefer short bullet lists and keep lines under ~60 characters.
```

### 7.3 알림 연동

입력 대기, 선택지, 작업 끝남 알림은 서버 설정 없이 동작합니다. Claude Code의 알림 문구를 그대로 받고 싶다면 [`extras/claude-notify.sh`](extras/claude-notify.sh)를 `~/.claude/`에 복사하고(`chmod +x`), 파일 안의 안내대로 `~/.claude/settings.json`의 hook에 등록합니다.

---

## 8. 키보드 및 단축키

Logitech K380 기준입니다. K380은 Fn+Esc로 Fn 잠금을 걸어 두면 F1–F12를 바로 쓸 수 있습니다.

| 키 | 동작 |
|---|---|
| Shift+Tab | Claude Code 모드 전환 (`ESC [ Z`) |
| Shift+Enter, Alt+Enter | 보내지 않고 줄바꿈 |
| Ctrl+Backspace | 단어 지우기 |
| Shift+Space | 한/영 전환 (휴대폰 키보드 설정을 따름) |
| Ctrl+Shift+V / C | 붙여넣기 / 복사 |
| Ctrl+Shift+P | 명령 모음 |
| Ctrl+Shift+K | 프롬프트 작성 (작성창에서 Ctrl+Enter로 보내기) |
| Ctrl+Shift+E | 파일 탐색기 (편집 중 Ctrl+S로 저장) |
| Ctrl+Shift+S | 출력에서 찾기 (Enter 이전 결과, Shift+Enter 다음 결과, Esc 닫기) |
| Ctrl+Alt+= / − | 글자 크기 |
| Ctrl+Alt+T | tmux 키 줄 보이기/숨기기 |
| Ctrl+Tab | 다음 세션 |
| CapsLock | Ctrl로 사용 (설정에서 켜기) |

하드웨어 키보드가 없을 때는 화면 키 줄을 씁니다. 기본 구성은 Tab, Esc, 커서 패드(`◀ ▶`), 방향키, 명령 모음(`⚡`), `/`, ⌫, Enter입니다. 설정 → 화면 키 줄 편집에서 ⇧Tab, Esc 두 번, ^X(대기열 보내기), ^O, ^C, Ctrl/Alt, 기호 키 등을 추가하고 순서를 바꿀 수 있습니다([3.6](#36-화면-구성-편집)).

---

## 9. 업데이트 정책

- 앱을 열 때 GitHub 릴리스를 확인합니다(최대 6시간에 한 번).
- 자동 업데이트를 켜면 새 버전을 받아 설치합니다. 기본은 Wi-Fi에서만 받습니다.
- 열린 세션이 있으면 모두 닫힐 때까지 설치를 미룹니다(설치하면 앱이 닫히기 때문). 설치가 끝나면 앱을 다시 열면 됩니다.
- 설치 전에 서명 인증서와 SHA-256 해시를 검증합니다([5장](#5-보안-및-개인정보-보호) 참고).
- 처음 한 번은 "이 출처의 앱 설치 허용"이 필요합니다.

---

## 10. 개발자 가이드

### 10.1 빌드 환경

| 도구 | 버전 |
|---|---|
| JDK | 17 |
| Gradle | 9.9.3 (wrapper 포함) |
| Android Gradle Plugin | 9.5.3 |
| Android SDK | platform `android-37.2`, build-tools 37.0.0 (compileSdk/targetSdk 37, minSdk 31) |
| Android NDK | 30.0.16248370 (x86_64 호스트 필요) |
| Go | `core/go.mod` 기준 (현재 1.27.4) |
| Node.js | 에뮬레이터 기준값을 다시 만들 때만 필요 (`tools/vt-reference`) |

### 10.2 빌드

```bash
bash scripts/build-core.sh        # Go 코어 → app/libs/core.aar (Windows: scripts/build-core.ps1)
./gradlew assembleDebug           # 디버그 빌드
./gradlew assembleRelease         # 릴리스 빌드 (서명 정보 필요)
```

릴리스 서명 정보는 저장소 밖의 `~/.panoterm/keystore.properties`(또는 `PANOTERM_KEYSTORE_PROPS`가 가리키는 파일)에서 읽습니다.

```
storeFile=/path/to/release.jks
storePassword=...
keyAlias=panoterm
keyPassword=...
```

### 10.3 테스트와 품질 관리

```bash
cd core && go test ./...                  # Go 코어: 테스트용 SSH 서버로 접속, keepalive, SFTP, 포워딩 검증
./gradlew testDebugUnitTest lintDebug     # Kotlin 단위·차등·렌더링 테스트 + lint
```

| 구분 | 내용 |
|---|---|
| 단위 테스트 | 입력(IME), 키 인코딩, 출력 감지, 에이전트 상태, 선택지·작업 중 감지(실제 Claude Code 화면 캡처), 자동완성, 백업 암호화, tmux 명령 등 |
| 차등 테스트 | 터미널 에뮬레이터(`VtDifferentialTest`), 승인 프롬프트·선택 범위 인식(`PanoTextDifferentialTest`), 링크 찾기(`TermTextDifferentialTest`)를 xterm.js 6.0.0 기반 JavaScript 기준 구현의 결과와 셀 단위로 비교. 고정 케이스, 실제 프로그램 녹화, 퍼징 입력 포함 |
| 렌더링 테스트 | Robolectric으로 Android 그래픽 스택에서 `TerminalView`와 주요 화면(호스트 목록·편집, 세 편집 화면, 터미널 상단바·키 줄·승인 바)을 다크·라이트로 그려 색과 글자 대비를 검증 |
| 정적 분석 | Android lint. 오류가 하나라도 있으면 CI 실패 (minSdk보다 새 API 사용 등) |

차등 테스트의 기준값은 [`tools/vt-reference`](tools/vt-reference/README.md)에서 만듭니다. 에뮬레이터 동작을 바꿨다면 기준값을 다시 만들고 차이를 확인하세요.

### 10.4 다국어 리소스

UI 문자열은 `app/src/main/res/values/strings.xml`(영어, 기본)과 `values-ko/strings.xml`(한국어)에 있습니다. 새 언어는 `values-<언어 코드>/strings.xml`을 추가하면 되고, Android 13 이상의 앱별 언어 목록은 빌드할 때 자동으로 생성됩니다.

### 10.5 서드파티 에셋

D2Coding과 라이선스 원문은 저장소에 포함되어 있습니다. 바꿀 때는 `scripts/fetch-assets.ps1`, Go 의존성이 바뀌면 `scripts/gen-go-licenses.ps1`을 실행합니다. 의존성 추가 규칙은 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md#5-의존성-추가-시-규칙)를 따릅니다.

---

## 11. CI/CD 및 릴리스 관리

### 11.1 파이프라인

| 워크플로 | 트리거 | 작업 |
|---|---|---|
| `CI` / test | `main` push, 모든 PR | Gradle wrapper 검증, Go 테스트, Go 코어 빌드, 앱 단위 테스트, lint, 디버그 빌드. Secret을 쓰지 않아 포크 PR에서도 안전합니다. |
| `CI` / emails | `main` push, 모든 PR | 새 커밋의 작성자·커미터 이메일이 GitHub noreply 주소인지 검사 |
| `Release` | `vX.Y.Z` 태그 | 서명된 APK 빌드, 서명 인증서 검증, SHA-256 계산, GitHub 릴리스 게시 |

### 11.2 버전 정책

- 버전은 `MAJOR.MINOR.PATCH` 형식을 따릅니다. 큰 구조 변경과 주요 기능은 MINOR, 수정과 작은 개선은 PATCH를 올립니다.
- 릴리스 후보(RC) 없이 정식 릴리스만 게시합니다.
- 버전별 변경 사항은 각 GitHub 릴리스에 게시됩니다.

### 11.3 릴리스 절차

1. 기능 브랜치에서 PR을 만들고 CI 통과 후 `main`에 병합합니다.
2. `release-notes/vX.Y.Z.md`를 쓰고 `app/build.gradle.kts`의 버전을 올려 커밋합니다.
3. `git tag vX.Y.Z && git push origin vX.Y.Z` → `Release` 워크플로가 APK를 게시하고, 설치된 앱은 자동 업데이트로 받습니다.

### 11.4 서명 키 관리

서명 키는 저장소에 없고 암호화된 Actions Secrets(`PANOTERM_KEYSTORE_B64`, `PANOTERM_STORE_PASSWORD`, `PANOTERM_KEY_ALIAS`, `PANOTERM_KEY_PASSWORD`)에만 있습니다. 릴리스 워크플로는 APK 서명 인증서가 `EXPECTED_CERT_SHA256`과 다르면 실패합니다(서명이 바뀌면 기존 설치본이 업데이트를 받을 수 없기 때문). 포크해서 따로 배포하려면 자체 키를 Secrets에 등록하고 이 값을 바꾸세요.

---

## 12. 프로젝트 구조

```
core/                    Go 코어 (gomobile → app/libs/core.aar)
  node.go                Tailscale (tsnet)
  ssh.go, extras.go      SSH 세션, keepalive, 업로드 정리, 포트 포워딩
  transfer.go            스트리밍 업로드·다운로드 (SFTP)
  files.go               파일 탐색기 (SFTP 목록·읽기·원자적 저장)
  keys.go, hwkey.go      키 생성·가져오기, 하드웨어 키 서명
  netenv*.go             Android 네트워크 정보 연동
app/src/main/
  java/dev/panoterm/     Android 앱 (Kotlin, Compose)
    term/                터미널 세션, 화면(TerminalView), 입력 처리, 자동완성, 출력 감지
    term/vt/             터미널 에뮬레이터 (xterm.js 6.0.0의 Kotlin 포팅)
    ui/                  화면 (호스트, 터미널, 파일 탐색기, 설정 등)
    data/                설정, 호스트, 키 저장소, 백업
    net/                 Tailscale 상태, 업데이트
  res/values*/           UI 문자열 (영어 기본, 한국어)
  assets/fonts/          D2Coding
  assets/licenses/       오픈소스 라이선스 원문
app/src/test/            단위·차등·렌더링 테스트와 기준값
extras/                  서버용 스크립트 (Claude 알림)
scripts/                 빌드·에셋·라이선스 스크립트
tools/vt-reference/      에뮬레이터 검증용 xterm.js 기준 도구 (기준값 생성·녹화·퍼징)
release-notes/           릴리스 노트 (Release 워크플로가 게시)
.github/                 CI·릴리스 워크플로, 이슈 템플릿, Dependabot
```

---

## 13. 알려진 제약 사항

- Android 12 미만과 32비트 기기는 지원하지 않습니다. 릴리스 APK는 arm64만 포함합니다.
- Android NDK가 x86_64 호스트용으로만 배포되어 ARM Linux에서는 APK를 만들 수 없습니다(CI에서 빌드).
- Mosh는 지원하지 않습니다. tmux와 자동 재연결로 세션을 유지합니다.
- OTP처럼 비밀번호 외의 입력을 요구하는 `keyboard-interactive` 인증은 지원하지 않습니다.
- 앱별 언어 선택은 Android 13 이상에서만 지원합니다. Android 12에서는 기기 언어를 따릅니다.

---

## 14. 지원 정책

| 항목 | 정책 |
|---|---|
| 지원 버전 | 최신 릴리스. 수정은 새 릴리스로만 제공하며 이전 버전으로 백포트하지 않습니다. |
| 버그 보고 | [GitHub Issues](../../issues) |
| 보안 취약점 | [SECURITY.md](SECURITY.md)의 비공개 제보 절차 |
| 기능 제안 | [GitHub Issues](../../issues) |

PanoTerm은 오픈 소스 프로젝트이며 응답 시간이나 가용성에 대한 보증(SLA)은 없습니다.

---

## 15. 라이선스 및 상표

PanoTerm 소스 코드는 [MIT 라이선스](LICENSE)로 배포됩니다. 포함된 서드파티 구성 요소와 라이선스는 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)에 정리되어 있으며, 앱의 **설정 → 오픈소스 라이선스**에서도 볼 수 있습니다.

Tailscale은 Tailscale Inc., WireGuard는 Jason A. Donenfeld, Claude는 Anthropic의 상표입니다. PanoTerm은 이들 회사와 관계가 없으며 보증을 받지 않았습니다.
