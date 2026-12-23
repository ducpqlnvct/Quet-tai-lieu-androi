# Quét Tài Liệu (Android)

Quét giấy tờ bằng điện thoại, xuất PDF tìm kiếm được, gửi Google Drive, OneDrive, Zalo hoặc lưu vào máy. Mọi xử lý chạy trên máy.

## Cài đặt
Cần Android 10 trở lên. GitHub tạo `chua-ky.apk` ở nhánh `ket-qua`; tệp này phải được ký bằng khóa riêng rồi mới cài được.

## Mã nguồn
| Tệp | Việc |
|---|---|
| `core/DocDetector.java` | Bắt 4 góc giấy, tinh chỉnh từng mép |
| `core/Enhancer.java` | Nắn phẳng, xóa bóng, làm trắng nền, làm nét chữ |
| `core/PdfWriter.java` | Ghi PDF kèm lớp chữ ẩn |
| `Camera.kt` | Chụp, tự chụp khi giấy đứng yên |
| `Ui.kt`, `Main.kt`, `Share.kt` | Giao diện, xử lý, gửi tệp |

Mỗi lần đẩy mã lên `main`, GitHub tự tạo APK và chạy thử trên máy ảo. Ảnh màn hình và nhật ký nằm ở nhánh `ket-qua`.

Khóa ký không nằm trong kho này. Luôn ký các bản sau bằng cùng một khóa thì mới cài đè được.
