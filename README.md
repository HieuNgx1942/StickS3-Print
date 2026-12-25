# M5Stack StickS3 + Android App v2.0 (`StickS3Companion.apk`)

Kết nối **Bluetooth Low Energy (BLE)** trực tiếp giữa **M5Stack StickS3** và **điện thoại Android** — **rảnh tay 100%**:

- **Tự động hoàn toàn (`2×A` → nói → `A` → kết quả tự hiện lên S3):** bấm đúp nút `A` trên StickS3, nói câu hỏi (không giới hạn 8 giây — stream trực tiếp IMA-ADPCM qua BLE), bấm `A` để dừng. Điện thoại tự nhận diện giọng nói (Android 13+ STT pipe, lỗi tự chuyển sang gửi thẳng file WAV lên Gemini Web), tự gửi câu hỏi vào **Gemini Pro Web**, tự chờ AI trả lời xong và bắn kết quả + công thức LaTeX 2D ngược lên StickS3!
- **Không đổi mạng Wi-Fi, không API Key, không lỗi `HTTP 429`:** điện thoại giữ nguyên 4G/5G/Wi-Fi; StickS3 chạy mát ở `80 MHz`.
- **Đọc trọn bộ Microsoft Office & văn bản:** `.docx`, `.xlsx`, `.pptx`, `.doc`, `.xls`, `.ppt`, `.odt`, `.ods`, `.odp`, `.csv`, `.tsv`, `.rtf`, `.html`, `.txt`, `.md` (hỗ trợ công thức Word Equation OMML → LaTeX, bảng biểu → thẻ dễ đọc).
- **Cập nhật trực tiếp (Hot-Update):** chỉnh sửa script Gemini/prompt/trích xuất sẽ cập nhật thẳng vào App mà **không cần cài lại APK**. Chỉ khi đổi mã Native/Java mới hiện nút **Cài bản APK mới 1 chạm**.

---

## Cài đặt & Sử dụng

### 1. Cài App Android v2.0 (`StickS3Companion.apk`)
- Chép [StickS3Companion.apk](file:///d:/Stick%20S3%20Print/build/StickS3Companion.apk) sang điện thoại Android → cài đặt (chỉ cần cài tay 1 lần).
- Mở App → cấp quyền Bluetooth & Micro → App tự kết nối **`M5StickS3-Reader`**.
- Vào tab **`AI Web`** đăng nhập tài khoản Google AI Pro 1 lần.

### 2. Các tab trong App Android
1. **`AI Web` (Gemini Pro Web):** nhận câu hỏi tự động từ Mic StickS3, theo dõi trạng thái, hoặc bấm thủ công **`📤 Gửi → S3`**.
2. **`Mic & Tra`:** nghe lại ghi âm từ S3, tra nhanh Wikipedia tiếng Việt bằng giọng nói, hoặc nhận Chia sẻ (`Share`) từ app khác.
3. **`Tài liệu` (Full Office):** mở hoặc chia sẻ trực tiếp file Word/Excel/PowerPoint/ODF/CSV/RTF/HTML/TXT/MD sang StickS3.
4. **`Cài đặt` (Tự động hóa & Hot-Update):**
   - Bật/tắt chế độ tự động hỏi AI, chọn tuyến nhận diện (`Tự động STT → WAV Gemini`, `Gửi thẳng WAV`, `STT → Wikipedia`), giữ màn hình ĐT sáng.
   - Nhập URL máy chủ cập nhật (chạy `.\tools\update_server.ps1` trên PC) → bấm **`🔄 Cập nhật ngay`**.

---

## Điều khiển trên StickS3 (`BtnA` mặt trước, `BtnB` cạnh bên)

| Chế độ | Thao tác | Chức năng |
| :--- | :--- | :--- |
| **Đọc bài** | Nhấn đúp `BtnA` (`2×A`) | **Thu âm không giới hạn → tự hỏi AI & hiện kết quả lên S3** |
| **Đang thu âm** | `BtnA` / `BtnB` | Dừng & gửi hỏi AI ngay / Hủy |
| **Đọc bài** | Nhấn `BtnA` / `BtnB` | Cuộn xuống / lên 1 trang (giữ để cuộn liên tục) |
| **Đọc bài** | Nhấn đúp `BtnB` hoặc `BtnA + BtnB` | Mở **Menu** (mục 1: **Hỏi AI giọng nói (2×A)**) |
| **Menu / Danh sách** | Nhấn `BtnB` / `BtnA` / giữ `BtnB` | Chuyển mục / Chọn / Thoát Menu |

---

## Lệnh build & phát hành OTA
- Build lại App Android & đồng bộ thư mục `ota\`: `.\AndroidApp\build_apk.ps1`
- Bật server Hot-Update / OTA trên mạng LAN: `.\tools\update_server.ps1`
- Nạp firmware lên StickS3: `.\tools\flash.ps1`
