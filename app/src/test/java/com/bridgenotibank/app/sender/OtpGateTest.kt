package com.bridgenotibank.app.sender

import org.junit.Assert.*
import org.junit.Test

/**
 * Unit tests cho OtpGate (Fail-Closed OTP & Auth Filter).
 * Ticket 08 – Sender Package Allowlist & Fail-Closed OTP Gate.
 */
class OtpGateTest {

    @Test
    fun `rejects empty or blank notifications fail-closed`() {
        assertTrue(OtpGate.isOtpOrAuth(""))
        assertTrue(OtpGate.isOtpOrAuth("   "))
        assertTrue(OtpGate.isOtpOrAuth(null))
    }

    @Test
    fun `rejects explicit OTP messages in Vietnamese and English`() {
        val samples = listOf(
            "Ma OTP cua ban la 123456. Khong chia se cho bat ky ai.",
            "Mã OTP của bạn là 654321, có hiệu lực trong 2 phút.",
            "Your OTP is 789012 for transaction verification.",
            "One-time password for your bank account is 445566.",
            "Ma xac thuc: 998811. Vui long khong tiet lo ma nay.",
            "Mã xác thực chuyển tiền là 112233.",
            "Mã xác minh giao dịch trực tuyến: 334455.",
            "Ma kich hoat Smart OTP la 556677.",
            "Mã của bạn là 482913",
            "482913"
        )
        for (sample in samples) {
            assertTrue("Phải chặn tin OTP: '$sample'", OtpGate.isOtpOrAuth(sample))
            val verdict = OtpGate.evaluate(sample)
            assertTrue("Verdict phải là Rejected", verdict is OtpGate.Verdict.Rejected)
        }
    }

    @Test
    fun `rejects login alerts and new device notifications`() {
        val samples = listOf(
            "Canh bao dang nhap tren thiet bi moi vao luc 12:30.",
            "Tài khoản của bạn vừa đăng nhập từ Chrome Windows.",
            "Login detected from unknown IP address.",
            "Yêu cầu đăng nhập từ thiết bị lạ lúc 08:45."
        )
        for (sample in samples) {
            assertTrue("Phải chặn cảnh báo đăng nhập: '$sample'", OtpGate.isOtpOrAuth(sample))
        }
    }

    @Test
    fun `rejects password and PIN changes`() {
        val samples = listOf(
            "Mat khau moi cua ban da duoc thiet lap thanh cong.",
            "Quên mật khẩu? Nhấn vào liên kết để đổi mật khẩu.",
            "Ma PIN the ATM vua duoc thay doi thanh cong.",
            "Khóa tài khoản do nhập sai mật khẩu quá 5 lần."
        )
        for (sample in samples) {
            assertTrue("Phải chặn thay đổi mật khẩu/PIN: '$sample'", OtpGate.isOtpOrAuth(sample))
        }
    }

    @Test
    fun `rejects bare numeric code with auth context in either order`() {
        val samples = listOf(
            "482913 la ma xac thuc cua ban, khong chia se.",
            "Xac thuc giao dich: 482913",
            "482913 dung de xac thuc giao dich chuyen tien",
            "482913 - ma bao mat cua ban",
            "Security code 771204 for your account"
        )
        for (sample in samples) {
            assertTrue("Phải chặn mã trần kèm ngữ cảnh OTP: '$sample'", OtpGate.isOtpOrAuth(sample))
        }
        // Mã giao dịch thường không bị chặn nhầm.
        assertFalse(OtpGate.isOtpOrAuth("TK +500.000 VND. Ma GD: 12345678. ND: ban hang"))
    }

    @Test
    fun `allows legitimate credit transaction notifications`() {
        val validCreditNotifications = listOf(
            "TK 123456789: +1,500,000 VND vao 12:30 26/11/2026. ND: Chuyen tien an trua.",
            "So du: +500.000d tu NGUYEN VAN A. Ref: 987654321.",
            "Giao dich tang: +2,000,000 VND tai TPBank vao 14:00.",
            "Tai khoan 0987654321 duoc ghi co 1000000 VND. So du moi: 5,432,100 VND.",
            "BIDV: Quy khach duoc nhan 250,000 VND tu 1903... vao 09:15."
        )
        for (sample in validCreditNotifications) {
            assertFalse("Không được chặn thông báo biến động số dư hợp lệ: '$sample'", OtpGate.isOtpOrAuth(sample))
            val verdict = OtpGate.evaluate(sample)
            assertTrue("Verdict phải là Allowed cho: '$sample'", verdict is OtpGate.Verdict.Allowed)
        }
    }

    // Đợt 9: memo chứa từ khóa yếu không giết credit thật.
    @Test
    fun `allows credit whose memo contains weak auth keywords`() {
        val samples = listOf(
            "TK +500.000 VND. ND: rut tien tra no",
            "TK +500.000 VND. ND: dang nhap giup em",
            "TK +500.000 VND. Loi nhan: doi mat khau xong chua",
            "TK +500.000 VND. ND: ma pin the cua anh"
        )
        for (sample in samples) {
            assertFalse("Memo chứa từ khóa yếu không được chặn credit: '$sample'", OtpGate.isOtpOrAuth(sample))
        }
    }

    // Đợt 9: footer khuyến cáo không giết credit, cảnh báo thật vẫn chặn.
    @Test
    fun `advisory footer does not block credit but real alert still blocked`() {
        assertFalse(
            OtpGate.isOtpOrAuth(
                "TK +500.000 VND. ND: ban hang. Quy khach khong cung cap mat khau cho bat ky ai."
            )
        )
        assertFalse(
            OtpGate.isOtpOrAuth(
                "TK +500.000 VND. ND: ban hang. Tuyet doi khong chia se mat khau."
            )
        )
        // Cảnh báo thật trong cùng câu với khuyến cáo vẫn bị chặn.
        assertTrue(
            OtpGate.isOtpOrAuth("Dang nhap thanh cong, khong chia se mat khau voi ai.")
        )
        assertTrue(
            OtpGate.isOtpOrAuth("Mat khau da duoc thay doi. Khong chia se mat khau.")
        )
    }

    // Đợt 9: tầng mạnh quét toàn văn kể cả trong memo — OTP thật vẫn chặn.
    @Test
    fun `strong otp signals inside memo still rejected`() {
        val samples = listOf(
            "TK +500.000 VND. ND: ma OTP 123456",
            "TK +500.000 VND. ND: ma xac thuc 123456",
            "TK +500.000 VND. ND: otp cua ban 998877",
            "TK +500.000 VND. ND: ma pin 123456",
            "123456 la ma pin cua ban"
        )
        for (sample in samples) {
            assertTrue("OTP/mã kèm số trong memo vẫn phải chặn: '$sample'", OtpGate.isOtpOrAuth(sample))
        }
    }

    // Đợt 17: footer CTA "đăng nhập ứng dụng để xem chi tiết" không
    // giết credit, cảnh báo đăng nhập thật vẫn chặn.
    @Test
    fun `bank app cta footer does not block credit but login alert still blocked`() {
        assertFalse(OtpGate.isOtpOrAuth(
            "TK +500.000 VND. ND: ban hang. Vui long dang nhap ung dung de xem chi tiet giao dich."
        ))
        assertFalse(OtpGate.isOtpOrAuth(
            "TK +500.000 VND. ND: ban hang. Đăng nhập ứng dụng để xem chi tiết."
        ))
        assertFalse(OtpGate.isOtpOrAuth(
            "Account +500,000 VND. Log in to the app to view details."
        ))
        assertTrue(OtpGate.isOtpOrAuth("Dang nhap thanh cong tren thiet bi moi."))
        assertTrue(OtpGate.isOtpOrAuth("Yeu cau dang nhap de xac nhan giao dich."))
        assertTrue(OtpGate.isOtpOrAuth(
            "Dang nhap thanh cong. Vui long dang nhap ung dung de xem chi tiet."
        ))
    }

    // Đợt 22: footer CTA thiếu "ứng dụng" và footer khuyến cáo nhắc
    // OTP không kèm mã số không giết credit; OTP thật vẫn chặn.
    @Test
    fun `cta without app and otp advisory footer do not block credit`() {
        assertFalse(OtpGate.isOtpOrAuth(
            "TK +500.000 VND. ND: ban hang. Vui lòng đăng nhập để xem chi tiết giao dịch."
        ))
        assertFalse(OtpGate.isOtpOrAuth(
            "TK +500.000 VND. ND: ban hang. Vui long dang nhap de kiem tra so du."
        ))
        assertFalse(OtpGate.isOtpOrAuth(
            "TK +500.000 VND. ND: ban hang. Ngân hàng không bao giờ yêu cầu cung cấp mã OTP/mật khẩu."
        ))
        assertFalse(OtpGate.isOtpOrAuth(
            "TK +500.000 VND. ND: ban hang. Khong bao gio cung cap ma OTP cho bat ky ai."
        ))
        // OTP thật: kèm mã số, kể cả trong câu khuyến cáo, vẫn chặn.
        assertTrue(OtpGate.isOtpOrAuth("Mã OTP của bạn là 123456. Không chia sẻ với ai."))
        assertTrue(OtpGate.isOtpOrAuth("Không chia sẻ mã OTP 123456"))
        assertTrue(OtpGate.isOtpOrAuth("TK +500.000 VND. ND: ban hang. Ma OTP 123456"))
        // Cảnh báo đăng nhập thật vẫn chặn.
        assertTrue(OtpGate.isOtpOrAuth("Yeu cau dang nhap de xac nhan giao dich."))
        assertTrue(OtpGate.isOtpOrAuth("Dang nhap thanh cong tren thiet bi moi."))
    }
}
