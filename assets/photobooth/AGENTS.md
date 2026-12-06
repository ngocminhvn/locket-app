# Photobooth — quy chuẩn bổ sung khung

Áp dụng cho mọi agent, contributor và công cụ tạo khung trong thư mục này. Luôn đọc catalog và importer hiện tại trước khi sửa. Không thay đổi engine camera chỉ để thêm mẫu.

## 1. Vị trí tài nguyên

| Đường dẫn tính từ gốc repo | Nội dung |
| --- | --- |
| `assets/photobooth/frames/<id>.webp` | Khung chính, được tải theo yêu cầu từ GitHub Raw; không đóng gói APK |
| `assets/photobooth/previews/<id>.webp` | Preview nhỏ, tải/cache khi hiển thị |
| `assets/photobooth/catalog.json` | Catalog remote, nguồn chính |
| `scripts/import-downloadable-photobooth.py` | Import và kiểm tra pack ZIP |

Assets Android hiện có (`app/src/main/assets/photobooth/`) chỉ là bản fallback offline ban đầu; không cập nhật chúng khi thêm mẫu remote.

URL runtime: `https://raw.githubusercontent.com/ngocminhvn/locket-app/main/assets/photobooth/frames/<id>.webp`.

Chỉ dùng tài nguyên có quyền phân phối. Không đưa ảnh người dùng, ảnh mẫu chụp thật, token hoặc dữ liệu riêng tư vào repo.

## 2. Quy chuẩn thiết kế và định dạng

- Canvas vuông đúng 1920 × 1920 px, WebP RGBA, giữ alpha thật ở mọi ô ảnh. Khung là một lớp phủ tĩnh, chứa đầy đủ chữ, viền và trang trí. Không dùng nền giả trong suốt, ảnh mẫu nằm trong ô, hoặc watermark không được yêu cầu.
- Giữ nguyên bố cục, thứ tự ô, màu sắc và trang trí từ mẫu được duyệt. Không tự vẽ lại hay thay thế thiết kế khi yêu cầu exact.
- Hỗ trợ 2, 3 hoặc 4 ô ảnh theo engine hiện tại. Không thêm số ô khác nếu chưa mở rộng và kiểm thử engine.
- Preview WebP vuông 384 × 384 px, đại diện đúng khung chính. Mục tiêu 15–40 KB; importer từ chối trên 100.000 byte.
- Khung chính ưu tiên khoảng 150–250 KB khi giữ được chất lượng/alpha; giới hạn runtime 5.000.000 byte. Không làm mất chi tiết, alpha hoặc làm lệch ranh giới ô để ép dung lượng.
- Không cần SVG, font, GIF, PNG dự phòng, thư viện render mới hoặc pipeline camera thứ hai.
- ID duy nhất dạng `f_` + 24 ký tự hex thường, ví dụ `f_14bcce4c5c46722788442055`. Tên file chính và preview giống ID.
- ID và nội dung khung đã phát hành nên bất biến. Nếu thay đổi khung, hình học hoặc bytes, tạo ID mới; không ghi đè cùng URL vì APK cũ vẫn giữ SHA-256 cũ. Không xóa file đã phát hành nếu còn cần hỗ trợ APK cũ.

## 3. Catalog JSON

Catalog là một mảng JSON. Mỗi phần tử có 6 trường. Ví dụ thực tế từ mẫu hiện có:

```json
{
  "id": "f_14bcce4c5c46722788442055",
  "name": "Double Monkey Meme Panels",
  "cells": [
    {"x": 0, "y": 0, "w": 1, "h": 0.4771},
    {"x": 0, "y": 0.5104, "w": 1, "h": 0.4813}
  ],
  "bytes": 180152,
  "sha256": "dab595c019e7f54ca461978ea37eed7ce63c93f2adb23c084d72f351d225eb34",
  "remote": true
}
```

- `cells`: thứ tự chụp đúng theo thứ tự mảng. Tọa độ gốc trên-trái, chuẩn hóa theo canvas: x = left/1920, y = top/1920, w = width/1920, h = height/1920. x,y >= 0; w,h > 0; x+w và y+h <= 1 (runtime có dung sai 0.001). Không đảo thứ tự hoặc để ô vượt canvas.
- Ô ảnh phải khớp chính xác vùng mở alpha. Kiểm tra ảnh ghép thử cho từng ô; tránh khe hở, che mất trang trí hoặc lộ ảnh ngoài vùng mở.
- `bytes`: kích thước file WebP chính thực tế, tính theo byte.
- `sha256`: SHA-256 của đúng bytes khung chính, 64 ký tự hex thường. Tính lại sau lần encode cuối; không dùng hash preview.
- `remote`: bắt buộc true đối với mẫu mới. Không thêm bản full vào `app/src/main/assets/photobooth/frames/` (assets Android); chỉ đặt ở `assets/photobooth/frames/` tại gốc repo.
- Không sao chép ID, số byte hay hash của ví dụ vào mẫu mới.

## 4. Thêm khung bằng ZIP (khuyến nghị)

Cấu trúc pack, có thể nằm dưới một thư mục chung:
```text
catalog.json
frames/
  <id>.webp
previews/
  <id>.webp
```

ZIP phải có đúng một catalog.json; mỗi mục catalog có cả hai WebP cùng ID. Từ gốc repo:

```bash
python3 scripts/import-downloadable-photobooth.py /path/to/new-pack.zip
git status --short
git diff -- assets/photobooth/catalog.json
git add assets/photobooth/frames/ assets/photobooth/previews/ assets/photobooth/catalog.json
git commit -m "Add downloadable Photobooth frames"
git push origin main
```

Importer kiểm tra ID, tọa độ, số ô, header WebP, bytes, SHA-256 và giới hạn preview. Nó giữ catalog cũ và từ chối mọi ID hoặc file trùng. Không sửa nội dung đã phát hành; tạo ID mới khi thay đổi. Importer hiện chưa kiểm tra kích thước pixel, alpha thật hoặc độ khớp hình học: kiểm tra riêng bằng trình đọc ảnh/Pillow và ghép thử. Không dùng script `prepare-photobooth-frames.py` cho pack remote: script đó chỉ dành cho 15 khung local cũ.

## 5. UI và hiệu năng — không thay đổi khi thêm mẫu

- Giữ dải chọn ngang LazyRow và BoothFrameItem dùng chung. Không chuyển grid, không tự thêm nhãn hay icon trang trí.
- Khung chưa tải: overlay tối 40%, icon download ở giữa; chỉ icon được phép tải, không thể chọn khung. Đang tải hiện spinner. Thành công bỏ overlay, không tự chọn khung. Thất bại có thể thử lại.
- Chỉ tải file chính theo thao tác người dùng. Không preload full pack, không polling, WorkManager, service nền hoặc lịch tải định kỳ.
- Lưu trong `filesDir/photobooth/frames/<id>-<sha256>.webp`. Tải file tạm, kiểm tra bytes, SHA-256, định dạng/kích thước rồi rename. Sử dụng offline qua lần mở app hoặc cập nhật APK nếu vẫn giữ nguyên ID/hash và dữ liệu ứng dụng.
- Giữ nguyên camera stable, timer mặc định tắt, hiệu ứng/filter đang áp dụng, cơ chế chụp đủ số ô và Canvas ghép cuối. Preview chỉ dùng tài nguyên thu nhỏ; không decode mọi khung full vào RAM.
- Engine đọc catalog cache/fallback ngay và kiểm tra catalog GitHub khi mở picker. Preview remote dùng LazyRow, ưu tiên item đang hiển thị rồi tải trước 6 item theo hướng vuốt và 2 item hướng ngược lại nếu chưa có cache/fallback; tối đa 3 tác vụ preview đồng thời. Vuốt chỉ đổi ưu tiên hàng đợi, không hủy các tác vụ đang tải; rời picker thì hủy. Preview lỗi được thử lại khi rời vùng prefetch rồi quay lại. Không tải cả catalog ảnh. Catalog lỗi hoặc mất mạng giữ nguyên dữ liệu hợp lệ trước đó. **Sau khi cài bản APK hỗ trợ catalog remote, thêm mẫu mới chỉ cần push GitHub, không cần build APK.** Không xóa khung đã phát hành khỏi catalog; giữ ID, metadata và file bất biến để khung đã tải tiếp tục dùng offline.

## 6. Checklist trước khi push

- [ ] ID mới không trùng, catalog cũ không mất mục ngoài dự kiến.
- [ ] WebP chính đúng 1920 × 1920, RGBA, alpha mở đúng từng ô; preview 384 × 384 và tương ứng khung chính.
- [ ] Bytes và SHA-256 chính xác; tọa độ chuẩn hóa, đúng thứ tự ảnh.
- [ ] Không có full WebP mới bên trong `app/src/main/assets/photobooth/frames/`.
- [ ] Diff chỉ gồm tài nguyên mới và catalog, không sửa camera/widget hoặc tính năng khác.
- [ ] Sau push, URL GitHub Raw trả HTTP 200 và bytes/hash khớp catalog.
- [ ] Mở lại picker trên bản APK hỗ trợ remote và kiểm tra mẫu mới xuất hiện không cần cập nhật APK.
- [ ] Trên Android: cuộn ngang, không chọn được khung chưa tải, icon tải hoạt động, tải lỗi thử lại được, tải xong không tự chọn, mở lại app offline vẫn dùng được.
- [ ] Chụp đủ ảnh cho từng bố cục mới, kết quả khớp preview; camera thường vẫn hoạt động như cũ.

Mã nguồn liên quan: `BoothTemplates.kt` (catalog/download/picker), `CreativeCapture.kt` (guide/Canvas), `CameraScreen.kt` (capture). Chỉ sửa engine nếu có yêu cầu riêng và kiểm thử tương ứng.
