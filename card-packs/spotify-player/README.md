# Spotify 플레이어 (`spotify-player`)

현재 재생 중인 곡의 앨범 아트, 곡 제목(긴 제목 자동 스크롤), 아티스트, 재생 진행률 및 재생/일시정지/이전/다음 컨트롤을 제공합니다.

## 연동 방식
- **Spotify 직접 OAuth (PKCE)**: 런처 설정 → 카드팩 설정에서 Spotify Client ID 입력 후 로그인
- **Home Assistant `media_player`**: HA 미디어 플레이어 엔티티 지정 (`haSpotifyEntity`)
- **자동 모드 (`AUTO`)**: 직접 로그인 우선, 미로그인 시 HA 엔티티 사용

## 설정 방법
웹 스튜디오의 **카드팩 · 기능별 설정** 탭 또는 런처 설정에서 `spotifyMode`와 `haSpotifyEntity`를 설정합니다.
