# 생각실천 안드로이드 앱

깜빡 잊기 전에 말하세요. 실천할 때까지 기억해 드립니다.

## 기능
- **순간 녹음**: 큰 마이크 버튼 → 한국어 음성 인식(안드로이드 기본 엔진) → 글자로 변환
- **시간 자동 인식**: "내일 오후 3시", "30분 뒤", "금요일 오전 10시", "다음 주 월요일 9시 반", "12월 25일"
- **기억 알림**: 정한 시간(+ 10분/30분/1시간 전 미리 알림)에 소리·진동·화면으로 알림
  - 앱을 닫아도, 화면이 꺼져 있어도 울림 (AlarmManager 알람 시계 방식)
  - 잠금 화면 위에 알림 화면이 뜨고 목소리로 할 일을 읽어 줌
  - 휴대폰을 다시 켜도 알람 유지
- **실천 확인**: 알림의 "실천했어요" / "10분 뒤 다시" 버튼, 오늘 실천 진행 막대, 못 한 일 표시
- 글자 크게 보기, 목소리 읽어주기 켜기/끄기

## 구조
| 파일 | 역할 |
|---|---|
| `app/src/main/assets/www/index.html` | 화면 전체 (웹 버전과 같은 파일) |
| `MainActivity.kt` | WebView, 음성 인식, 음성 읽기(TTS), 권한 |
| `AlarmStore.kt` | 알람 예약·저장, 알림 버튼 결과 전달 |
| `Notif.kt` | 알림 채널, 알림 모양과 버튼 |
| `Receivers.kt` | 알람 울림, 알림 버튼, 재부팅 후 다시 예약 |

## 빌드
Android SDK(platform 35, build-tools 35)와 JDK 17 이상이 필요합니다.
```bash
./gradlew assembleDebug        # 테스트용 APK
./gradlew bundleRelease        # 플레이스토어용 AAB (서명 키 필요)
```

## 플레이스토어 올리기 전 할 일
1. 서명 키 만들기(`keytool`) 후 `app/build.gradle.kts` 의 release 에 signingConfig 추가
2. `applicationId`(현재 `com.saenggak.silcheon`) 확정 — 출시 후에는 바꿀 수 없음
3. 개인정보처리방침 페이지 (마이크 사용: 음성은 글자 변환에만 쓰이고, 기록은 휴대폰 안에만 저장)
4. Play Console 신고: `USE_EXACT_ALARM`(알림·리마인더가 핵심 기능), `USE_FULL_SCREEN_INTENT`(알람 화면)
