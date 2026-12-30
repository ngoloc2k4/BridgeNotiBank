# BridgeNotiBank — Design System & UI/UX Guidelines (DESIGN.md)

## 1. Triết Lý & Chế Độ Bề Mặt (Surface Mode: OPERATE)
BridgeNotiBank là công cụ điều hành và giám sát tài chính cửa hàng. Giao diện tuân thủ chế độ **`Operate`**:
- **Khả năng quét nhanh (High Scanability):** Thông tin quan trọng (số tiền, tên ngân hàng, nội dung chuyển tiền, thời gian) đập vào mắt trong 0.5 giây; không dùng hiệu ứng trang trí thừa thãi.
- **Độ tin cậy tuyệt đối (Fail-Closed & High Contrast):** Mọi chữ viết, số liệu đều đạt chuẩn độ tương phản WCAG AAA (tối thiểu 7:1 cho text chính, 4.5:1 cho text phụ).
- **Loại bỏ triệt để Anti-patterns ("AI Slop" & Craft Floor Bans):**
  - CẤM gradient chữ (gradient text). Nhấn mạnh bằng kích thước hoặc độ đậm (font-weight).
  - CẤM thẻ lồng thẻ (nested cards). Sử dụng khoảng cách (spacing), đường chia phẳng (flat dividers) và phân cấp chữ.
  - CẤM nhãn thừa (eyebrow / kicker) nằm phía trên tiêu đề chính. Tiêu đề mang trọng lượng tự thân.
  - CẤM hiệu ứng quầng sáng tối màu (zero-offset colored dark glow halo). Sử dụng viền phẳng sắc nét `border: 1px solid #334155` hoặc bóng đổ vật lý có độ nhòe tự nhiên.
  - CẤM dùng icon emoji hoặc ký tự unicode thay cho hệ thống biểu tượng. Sử dụng 100% SVG icon nét đơn nhất quán (stroke 2px).
  - CẤM cỡ chữ siêu nhỏ (< 12px) cho nội dung đọc. Cỡ chữ nhãn tối thiểu 13px, nội dung 14-16px, số tiền 28-36px.

---

## 2. Bảng Màu Ngữ Nghĩa Chuẩn Ngân Hàng & Thương Mại (Banking & Merchant Tokens)

Thay vì dùng tông màu neon "cyberpunk AI" (slate/emerald/indigo), ứng dụng chuyển hoàn toàn sang bảng màu thương mại / ngân hàng thực tế (tương tự Techcombank, MoMo, Square POS):

| Token Name | Hex Code | Ứng dụng thực tế | Tỉ lệ tương phản |
| :--- | :--- | :--- | :--- |
| `color_bg_app` | `#030712` | Nền chính toàn bộ ứng dụng (Aceternity Deep Obsidian) | Nền chuẩn uy tín |
| `color_surface` | `#0B1120` | Khung thẻ Bento, thanh AppBar, bảng đối soát | Nền bề mặt thương mại |
| `color_surface_secondary` | `#131F37` | Trạng thái nhấn, ô nhập mã PIN 6 số | Nền tương tác |
| `color_surface_elevated` | `#131F37` | Bề mặt nổi, thẻ Hero, thanh điều hướng | Nền chiều sâu |
| `color_border` | `#1E2D4A` | Đường viền phân cách hàng và hairline 1px | Phân cách nét sắc sảo |
| `color_text_primary` | `#F9FAFB` | Tiêu đề chính, số tiền giao dịch, trạng thái quan trọng | **19.1:1** (Đạt WCAG AAA) |
| `color_text_secondary` | `#94A3B8` | Nhãn phụ, thời gian, tên ngân hàng, nội dung CK | **6.8:1** (Đạt WCAG AA & AAA) |
| `color_inflow_green` | `#10B981` | Số tiền nhận (+VND), chỉ báo giao dịch tiền về (Laser Emerald) | **10.2:1** trên nền tối |
| `color_inflow_green_bg` | `#064E3B` | Nền badge trạng thái thành công | Kết hợp viền #047857 |
| `color_brand_blue` | `#2563EB` | Nút hành động chính (Royal Trust Blue) | Tương phản chữ trắng 5.4:1 |
| `color_warning` | `#F59E0B` | Cảnh báo quyền, hàng đợi đang đồng bộ | **10.5:1** trên nền tối |
| `color_danger` | `#EF4444` | Trạng thái tắt chuông, thu hồi kết nối | **6.5:1** trên nền tối |

---

## 3. Hệ Thống Phân Cấp Chữ & Số Liệu (Typography & Tabular Numerals)

1. **Số Tiền Lớn (Hero Amount - POS Glance View):**
   - Kích thước: `32px` - `36px` (28sp - 32sp native).
   - Trọng lượng: `font-weight: 700`.
   - Tính chất: Bắt buộc `font-variant-numeric: tabular-nums` để các chữ số cùng độ rộng, không nhảy giật khi số thay đổi.
2. **Tiêu Đề Màn Hình (Screen Title):**
   - Kích thước: `18px` - `20px` Bold, màu `#F8FAFC`.
3. **Tiêu Đề Mục (Section Title):**
   - Kích thước: `14px` Bold, màu `#F8FAFC`. Không dùng kicker/eyebrow thừa thãi.
4. **Nội Dung Danh Sách (List Item Content):**
   - Tiêu đề dòng (Tên ngân hàng, số tiền): `15px` Semi-bold.
   - Dòng phụ (NDCK, thời gian, số tài khoản): `13px` Regular, màu `#94A3B8`.
5. **Nhãn Trạng Thái & Badge (Badges & Tags):**
   - Kích thước: `13px` Medium, padding `4px 10px`, bo góc vừa vặn `6px`.

---

## 4. Kết Quả Usability Audit (Nielsen's 10 Heuristics) & Cải Tiến Kiến Trúc

| # | Heuristic | Vấn đề trong bản cũ | Giải pháp thiết kế mới |
|---|---|---|---|
| 1 | **Visibility of status** | Không thấy rõ trạng thái chạy ngầm, pin, và kết nối ntfy | Thêm thanh giám sát hệ thống thời gian thực (Trạng thái dịch vụ, trạng thái stream ntfy, Pin & sạc, Mạng Wi-Fi) |
| 2 | **Match real world** | Dùng thuật ngữ máy móc (Outbox, SQLite buffer, Sequence) | Sử dụng ngôn ngữ bán hàng thực tế: "Biến động số dư", "Hôm nay nhận", "Khách vừa chuyển", "Nội dung CK" |
| 3 | **User control & freedom** | Khó đóng modal, không thể nghe lại chuông nếu quán ồn | Thêm nút "🔊 Nghe lại chuông" tức thì tại màn hình POS; drawer chi tiết vuốt đóng nhẹ nhàng |
| 4 | **Consistency & standards** | Dính 24 lỗi cơ học (thẻ lồng thẻ, quầng sáng tối, tương phản yếu, chữ 11px) | Làm phẳng toàn bộ bố cục, tăng cỡ chữ tối thiểu lên 13px, loại bỏ quầng sáng, 100% SVG icons |
| 5 | **Error prevention** | Nhập mã 6 số dễ nhầm, thiếu hướng dẫn quyền Android | Ô nhập PIN 6 số tự nhảy con trỏ, đồng hồ đếm ngược 10 phút, checklist quyền có giải thích lý do |
| 6 | **Recognition over recall** | Onboarding dài dòng buộc người dùng phải đọc nhiều chữ | Thiết kế Stepper 3 bước trực quan: 1. Chọn vai trò -> 2. Cấp quyền -> 3. Ghép đôi |
| 7 | **Flexibility & efficiency** | Thu ngân không thể tra cứu nhanh giao dịch khi khách hỏi | Thêm thanh lọc nhanh tại POS và tìm kiếm thông minh theo số tiền/tên ngân hàng/nội dung tại Receiver |
| 8 | **Aesthetic & minimalist** | Trang trí viền màu lòe loẹt, thẻ lồng thẻ gây rối mắt | Bố cục dạng danh sách phẳng (Flat Rows), phân cách bằng hairline 1px `#2D3B55`, khoảng thở thoáng |
| 9 | **Recover from errors** | Khi mất mạng hoặc rớt kết nối chỉ báo chung chung | Banner cảnh báo trạng thái mạng kèm nút hành động "Thử kết nối lại" và đếm số giao dịch chờ gửi |
| 10| **Help & documentation** | Người dùng không biết tại sao app cần quyền Notification hoặc Overlay | Giải thích đúng 1 câu ngắn gọn dưới mỗi quyền (Ví dụ: "Quyền đọc thông báo để bắt biến động tiền về từ app ngân hàng") |

---

## 5. Đặc Tả 4 Màn Hình Cốt Lõi (Screen Blueprints)

### 5.1 Onboarding & Thiết Lập Vai Trò (Setup Stepper)
- **Bước 1: Chọn vai trò thiết bị**
  - `SENDER`: Máy nhận biến động (Cắm sạc tại quầy, cài sẵn app ngân hàng).
  - `RECEIVER`: Điện thoại chủ quán / quản lý (Xem biến động từ xa, đọc TTS giọng nói).
  - `POS`: Màn hình thu ngân (Hiển thị tiền to rõ, chuông Ting Ting, nổi trên app bán hàng).
- **Bước 2: Cấp quyền hệ thống** (Checklist các quyền với toggle bật/tắt và trạng thái xanh khi đã cấp).
- **Bước 3: Ghép đôi an toàn** (Nhập mã 6 số từ máy chủ, hiển thị thời hạn 10 phút, tự động kết nối).

### 5.2 Màn Hình SENDER (Máy Trạm Chuyển Tiếp)
- Header: Trạng thái máy trạm (Đang chạy ngầm · Ping 42ms · Pin 95% Đang sạc).
- Khối thống kê: Số giao dịch đã chuyển hôm nay (`48 giao dịch`) · Giao dịch cuối (`18:30:12`).
- Danh sách ứng dụng ngân hàng được giám sát (Vietcombank, MB Bank, Techcombank, ACB, BIDV) với Switch bật/tắt.
- Công cụ kiểm tra nhanh: Nút "Bắn thử thông báo giả lập" để test ngay khi thiết lập.
- Lịch sử 5 lần chuyển gần nhất với trạng thái xử lý mã hóa.

### 5.3 Màn Hình RECEIVER (Hộp Thư Chủ Quán)
- Header: Tổng thu hôm nay (`+ 14.850.000 đ` · `42 giao dịch`).
- Thanh tìm kiếm: Lọc tức thì theo số tiền, tên ngân hàng hoặc nội dung chuyển khoản.
- Danh sách giao dịch phân theo ngày:
  - Hiển thị logo ngân hàng SVG, tên ngân hàng, thời gian tương đối.
  - Số tiền xanh ngọc nổi bật `+ 250.000 đ`.
  - Nội dung chuyển khoản in đậm.
- Drawer / Bottom Sheet chi tiết: Mở khi nhấp vào giao dịch, hiển thị mã tham chiếu, tài khoản nhận, thiết bị gửi.
- Cấu hình Giờ Yên Tĩnh (Quiet Hours): Bật/tắt đọc giọng nói ban đêm.

### 5.4 Màn Hình POS Thu Ngân (Cashier Glance View)
- Màn hình liếc nhìn tức thì (Glanceable):
  - **Số tiền khổng lồ**: `+ 350.000 đ` (Font 34px Bold, màu `#34D399`).
  - **Ngân hàng & thời gian**: `MB Bank · 18:32:05 (Vừa xong)`.
  - **Nội dung thanh toán**: `BAN 08 TO PHO BO`.
- Công cụ tại quầy:
  - Nút **"🔊 Nghe lại chuông"**: Phát lại âm thanh Ting-Ting vừa nhận.
  - Nút **"Chế độ Nổi (Overlay)"**: Bật/tắt cửa sổ nổi trên app bán hàng (KiotViet/Sapo).
- Danh sách 50 giao dịch gần nhất dạng bảng đối soát rõ ràng, cuộn mượt.
