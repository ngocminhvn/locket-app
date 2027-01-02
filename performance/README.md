# Đo hiệu năng LocketX

Dùng máy thử riêng, giữ cùng dữ liệu và trạng thái pin khi so sánh hai bản. Build Rust như CI trước khi cài. Bản profile có package riêng và tắt đăng ký push.

```sh
gradle -PlocketXProfileCapture=true :app:installProfileCapture
gradle -PlocketXProfileCapture=true :performance:connectedDebugAndroidTest
```

Đo khởi động lạnh 5 lần trên máy thật. Đăng nhập tài khoản thử, cấp quyền và mở feed có ít nhất 21 Moment trước khi đo cuộn. Chỉ chạy riêng phương thức cuộn để tránh khởi động lại ứng dụng.

```sh
gradle -PlocketXProfileCapture=true :performance:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.locket.measure.MediaBenchmark#feedFrames \
  -Pandroid.testInstrumentationRunnerArguments.feedReady=true
python3 scripts/benchmark-android.py --package com.locket.app.profile measure --label candidate --memory --frames
```

Script ghi PSS sau mỗi 25 lượt vuốt và khi chuyển tài khoản rồi quay lại. PSS tăng có thể do cache. Kiểm tra heap nếu mức sử dụng không ổn định sau nhiều vòng. Để xem thời gian từ lúc chuẩn bị player đến frame đầu tiên, bật log tạm thời trên máy thử.

```sh
adb shell setprop log.tag.LocketXPlayback DEBUG
adb logcat -s LocketXPlayback:D
adb shell setprop log.tag.LocketXPlayback INFO
```

Các quy tắc lớp bổ sung trong baseline-prof.txt được chọn thủ công. Đối chiếu với dữ liệu ART trên thiết bị trước khi thay thế.

```sh
python3 scripts/benchmark-android.py --package com.locket.app.profile collect-profile --output candidate-prof.txt
```
