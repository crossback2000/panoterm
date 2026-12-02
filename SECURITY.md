# 보안 정책 / Security Policy

[한국어](#한국어) | [English](#english)

---

## 한국어

### 지원 버전

| 버전 | 보안 수정 |
|---|---|
| 최신 릴리스 | ✅ 제공 |
| 이전 릴리스 | ❌ 제공하지 않음. 앱 내 자동 업데이트로 최신 버전을 유지하세요. |

### 취약점 제보

보안 취약점은 **공개 이슈로 올리지 마세요.** 저장소의 **Security 탭 → [Report a vulnerability](../../security/advisories/new)** 로 비공개 제보해 주세요. 제보 내용은 관리자에게만 보입니다.

제보에 다음 내용을 넣어 주시면 확인이 빨라집니다.

- 영향받는 버전 (앱의 설정 → 정보, 또는 버그 보고서의 환경 정보)
- 재현 절차와 필요한 조건 (서버 설정, 네트워크 구성 등)
- 예상되는 영향 (예: 키 유출, 인증 우회, 원격 코드 실행)
- 가능하면 개념 증명(PoC)

### 처리 절차

1. 제보를 확인하고 재현합니다.
2. 수정 버전을 준비해 릴리스하고, 설치된 앱은 자동 업데이트로 받습니다.
3. 수정이 배포된 뒤 GitHub Security Advisory로 공개하며, 원하시면 제보자를 명시합니다.

PanoTerm은 오픈 소스 프로젝트입니다. 최선을 다해 처리하지만 응답 시간을 보증하지는 않습니다.

### 범위

| 범위 안 | 범위 밖 |
|---|---|
| Android 앱과 Go 코어(`core.aar`)의 코드 | Tailscale, OpenSSH 등 외부 프로젝트 자체의 취약점 (해당 프로젝트에 제보) |
| 키·비밀번호 보관, 백업 암호화, 업데이트 검증 | 루팅된 기기나 사용자가 직접 설치한 악성 앱을 전제로 한 공격 |
| 릴리스 워크플로와 서명 절차 | 사용자가 직접 켠 기능의 문서화된 동작 (예: OSC 52 클립보드 허용) |

보안 설계의 세부 사항은 [DESIGN.md의 8장](DESIGN.md#8-데이터-보호와-보안-통제)을 참고하세요.

---

## English

### Supported versions

| Version | Security fixes |
|---|---|
| Latest release | ✅ Yes |
| Earlier releases | ❌ No. Keep the app current with in-app auto-update. |

### Reporting a vulnerability

**Do not open a public issue** for a security vulnerability. Report it privately from the repository's **Security tab → [Report a vulnerability](../../security/advisories/new)**. Only the maintainers can see the report.

Including the following helps us confirm it quickly:

- Affected version (Settings → About in the app, or the environment section of a bug report)
- Steps to reproduce and required conditions (server configuration, network setup, …)
- Expected impact (e.g. key disclosure, authentication bypass, remote code execution)
- A proof of concept, if possible

### Handling process

1. We confirm and reproduce the report.
2. We prepare and release a fixed version; installed apps receive it through auto-update.
3. Once the fix is out, we publish a GitHub Security Advisory, crediting the reporter if they wish.

PanoTerm is an open source project. Reports are handled on a best-effort basis, with no guaranteed response time.

### Scope

| In scope | Out of scope |
|---|---|
| Code of the Android app and the Go core (`core.aar`) | Vulnerabilities in external projects such as Tailscale or OpenSSH themselves (report them upstream) |
| Key and password storage, backup encryption, update verification | Attacks that assume a rooted device or malware the user installed |
| The release workflow and signing process | Documented behavior of features the user enabled (e.g. allowing OSC 52 clipboard) |

For security design details, see [section 8 of DESIGN.en.md](DESIGN.en.md#8-data-protection-and-security-controls).
