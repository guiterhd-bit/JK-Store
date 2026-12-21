# JK Store

1. Sửa `catalog_url` trong `app/src/main/res/values/strings.xml` thành link raw của `catalog.json`.
2. Mỗi lần bạn sửa file trên GitHub, tab Actions sẽ tự build lại APK.
3. Tải APK ở mục Artifacts của lần chạy mới nhất.

## Cách cài ứng dụng (giống MiHD Store)
- Tải APK bằng `DownloadManager` của Android, lưu vào thư mục riêng của app.
- Tải xong mở trình cài đặt hệ thống bằng uri do DownloadManager cấp. Không dùng ADB.
- `targetSdk 25` để dùng đường cài "nguồn không xác định" kiểu cũ, chạy được trên Android 5.1.1 đến Android 9 trở lên.
- Lần cài đầu có thể phải bật "Cài ứng dụng không rõ nguồn" cho JK Store.

## Giao diện
Mỗi lần focus sang một ứng dụng khác, toàn bộ màu nhấn và nền đổi sang một màu ngẫu nhiên (luôn lệch rõ so với màu trước).
