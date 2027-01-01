package com.bridgenotibank.app.sender

import org.junit.Assert.*
import org.junit.Test

class BankNotificationParserTest {

    @Test
    fun testParseVietcombankCredit() {
        val result = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "VCB Digibank",
            text = "Bien dong so du: +500,000 VND vao 12:30 27/11/2026. ND: NGUYEN VAN A chuyen tien. Ref: VCB998877",
            bigText = ""
        )

        assertNotNull("Should parse Vietcombank credit", result)
        assertEquals(500_000L, result?.amountMinor)
        assertEquals("Vietcombank", result?.bankLabel)
        assertTrue(result?.memo?.contains("NGUYEN VAN A") == true)
    }

    @Test
    fun testParseMbBankCredit() {
        val result = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "TK 1234567890 | GD: +1,250,000 VND | 27/11/26 10:15 | So du: 15,200,000 VND | ND: BAN 12 TO PHO | Ma GD: MB12345678",
            bigText = ""
        )

        assertNotNull("Should parse MB Bank credit", result)
        assertEquals(1_250_000L, result?.amountMinor)
        assertEquals("MB Bank", result?.bankLabel)
        assertEquals("BAN 12 TO PHO", result?.memo)
        assertEquals("MB12345678", result?.txId)
    }

    @Test
    fun testParseTechcombankCredit() {
        val result = BankNotificationParser.parseNotification(
            packageName = "vn.com.techcombank.bb.app",
            title = "Techcombank",
            text = "Tai khoan 1903... cong 2.500.000 d luc 09:30. Loi nhan: THANH TOAN DON HANG 88. Ref: FT263319001",
            bigText = ""
        )

        assertNotNull("Should parse Techcombank credit", result)
        assertEquals(2_500_000L, result?.amountMinor)
        assertEquals("Techcombank", result?.bankLabel)
        assertEquals("THANH TOAN DON HANG 88", result?.memo)
        assertEquals("FT263319001", result?.txId)
    }

    @Test
    fun testParseMomoCredit() {
        val result = BankNotificationParser.parseNotification(
            packageName = "com.mservice.momopay",
            title = "MoMo",
            text = "Bạn vừa nhận được +150.000đ từ Trần Văn B. Lời nhắn: Tien ca phe sang",
            bigText = ""
        )

        assertNotNull("Should parse MoMo transfer in", result)
        assertEquals(150_000L, result?.amountMinor)
        assertEquals("MoMo", result?.bankLabel)
    }

    @Test
    fun testRejectDebitNotification() {
        val debitResult = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "VCB Digibank",
            text = "So du giam -200,000 VND. ND: Thanh toan tien dien",
            bigText = ""
        )

        assertNull("Should reject debit notifications", debitResult)

        val debitPaymentResult = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "VCB Digibank",
            text = "Giao dịch thanh toán thành công 45.000 VND tại Highlands Coffee",
            bigText = ""
        )
        assertNull("Should reject purchase payments that lack credit indicators", debitPaymentResult)
    }

    @Test
    fun testCustomTelegramTemplateFormatting() {
        val template = """🔔 <b>TIỀN VỀ (+{amount})</b>
🏦 Ngân hàng: {bank}
💰 Số tiền: +{amount}
📝 Nội dung: {content}
🔖 Mã GD: {txId}
⏰ Thời gian: {time}"""

        val formatted = template
            .replace("{amount}", "250.000 đ")
            .replace("{bank}", "MB Bank")
            .replace("{content}", "BAN 12 TO PHO")
            .replace("{txId}", "TX123456")
            .replace("{time}", "12:30:00 27/11/2026")

        assertTrue(formatted.contains("+250.000 đ"))
        assertTrue(formatted.contains("MB Bank"))
        assertTrue(formatted.contains("BAN 12 TO PHO"))
        assertTrue(formatted.contains("TX123456"))
    }

    @Test
    fun testCustomAppRegexOverride() {
        val customConfig = com.bridgenotibank.app.storage.CustomAppRegexConfig(
            packageName = "com.custom.bank",
            amountRegex = """tien ve\s*:\s*([0-9.]+)""",
            memoRegex = """loi nhan\s*:\s*([a-zA-Z0-9\s]+)""",
            txIdRegex = """ma\s*:\s*([A-Z0-9]+)"""
        )

        val result = BankNotificationParser.parseNotification(
            packageName = "com.custom.bank",
            title = "Custom Bank Alert",
            text = "Cong tien! tien ve: 750.000, loi nhan: DON HANG BAN 9, ma: CUST9988",
            bigText = "",
            customConfig = customConfig
        )

        assertNotNull("Should parse via custom regex override", result)
        assertEquals(750_000L, result?.amountMinor)
        assertEquals("DON HANG BAN 9", result?.memo)
        assertEquals("CUST9988", result?.txId)
    }

    @Test
    fun testTestRegexOnSample() {
        val sample = "Cong tai khoan +350,000 VND. ND: NGUYEN VAN C CHUYEN TIEN. GD: VCB112233"
        val (amt, memo, tx) = BankNotificationParser.testRegexOnSample(
            sampleText = sample,
            amountRegexStr = BankNotificationParser.DEFAULT_AMOUNT_REGEX,
            memoRegexStr = BankNotificationParser.DEFAULT_MEMO_REGEX,
            txIdRegexStr = BankNotificationParser.DEFAULT_TXID_REGEX
        )

        assertEquals("350,000", amt)
        assertEquals("NGUYEN VAN C CHUYEN TIEN", memo)
        assertEquals("VCB112233", tx)
    }

    @Test
    fun testJsonPayloadExtractionAndParsing() {
        val markdownAiResponse = """
            Chào bạn, dưới đây là cấu hình Regex bóc tách cho ứng dụng của bạn:
            ```json
            {
              "amountRegex": "\\+([0-9,]+)\\s*VND",
              "memoRegex": "ND:\\s*(.*)",
              "txIdRegex": "GD:\\s*([A-Za-z0-9]+)"
            }
            ```
            Chúc bạn thành công!
        """.trimIndent()

        var cleaned = markdownAiResponse.trim()
        val startBrace = cleaned.indexOf('{')
        val endBrace = cleaned.lastIndexOf('}')
        assertTrue("Must locate opening and closing brace", startBrace != -1 && endBrace > startBrace)
        cleaned = cleaned.substring(startBrace, endBrace + 1)

        val obj = org.json.JSONObject(cleaned)
        assertEquals("\\+([0-9,]+)\\s*VND", obj.getString("amountRegex"))
        assertEquals("ND:\\s*(.*)", obj.getString("memoRegex"))
        assertEquals("GD:\\s*([A-Za-z0-9]+)", obj.getString("txIdRegex"))
    }

    @Test
    fun testIgnoresPhoneNumberAndAllowsDashInMemo() {
        val phoneOnly = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "Vietcombank",
            text = "Khach hang +84901234567 da dang ky nhan tin",
            bigText = ""
        )
        assertNull(phoneOnly)

        val dashInMemo = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "Vietcombank",
            text = "Tai khoan 0987654321 ghi co 500,000 VND. ND: Thanh toan HD-001",
            bigText = ""
        )
        assertNotNull(dashInMemo)
        assertEquals(500_000L, dashInMemo?.amountMinor)
    }

    // --- Đợt 1: parser fail-closed ---

    @Test
    fun testParseBidvAndAgribankCredit() {
        val bidv = BankNotificationParser.parseNotification(
            packageName = "com.vnpay.bidv",
            title = "BIDV SmartBanking",
            text = "TK 123456 ghi có +300.000 VND. ND: KHACH HANG THANH TOAN. So du: 5.300.000 VND",
            bigText = ""
        )
        assertEquals(300_000L, bidv?.amountMinor)

        val agribank = BankNotificationParser.parseNotification(
            packageName = "com.vnpay.agribank",
            title = "Agribank Plus",
            text = "Agribank: +200,000VND vao TK 1500xxx luc 08:15. So du 1,200,000VND",
            bigText = ""
        )
        assertEquals(200_000L, agribank?.amountMinor)
        // Không có mã GD thật thì txId rỗng, không sinh mã giả theo thời gian.
        assertEquals("", agribank?.txId)
    }

    @Test
    fun testFallbackAmountSkipsBalance() {
        val result = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "Vietcombank",
            text = "So du: 15.200.000 VND. Tien vao: 150.000 VND. ND: BAN HANG",
            bigText = ""
        )
        assertEquals(150_000L, result?.amountMinor)
    }

    @Test
    fun testRejectBalanceOnlyAndNhanDien() {
        val result = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "Vietcombank",
            text = "So du tai khoan: 15.200.000 VND. Nhan dien khuon mat thanh cong",
            bigText = ""
        )
        assertNull(result)
    }

    @Test
    fun testRejectNguoiNhanOutgoing() {
        val result = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "Chuyen khoan thanh cong. Nguoi nhan: NGUYEN VAN A. So tien: 150.000 VND. So du: 1.000.000 VND",
            bigText = ""
        )
        assertNull(result)
    }

    @Test
    fun testRejectNhanhSubstring() {
        val result = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "Vietcombank",
            text = "Giao dich nhanh 150.000 VND tai quay. Cam on quy khach",
            bigText = ""
        )
        assertNull(result)
    }

    @Test
    fun testRejectDebitWithPhone84() {
        val withDebitPhrase = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "Vietcombank",
            text = "TK bi tru -200.000 VND. LH +84 901 234 567",
            bigText = ""
        )
        assertNull(withDebitPhrase)

        val debitAmountOnly = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "Vietcombank",
            text = "GD -200.000 VND, so du 800.000 VND. LH +84901234567",
            bigText = ""
        )
        assertNull(debitAmountOnly)
    }

    @Test
    fun testRejectPaymentSuccessWithTruWord() {
        val result = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "Vietcombank",
            text = "Thanh toan thanh cong, tru 45.000 VND vao the ghi no",
            bigText = ""
        )
        assertNull(result)
    }

    @Test
    fun testTruSubstringDoesNotRejectCredit() {
        val result = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "Nhan 150.000 VND. ND: TRUNG TAM DAO TAO thanh toan thanh cong",
            bigText = ""
        )
        assertEquals(150_000L, result?.amountMinor)
    }

    // --- Đợt 8: txId không bắt sai nhãn dính chữ / ứng viên không chữ số ---

    @Test
    fun testTxIdLabelNeedsWordBoundary() {
        // "Ref" trong "Reference" không phải nhãn: không ra "erence".
        val reference = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "VCB Digibank",
            text = "Bien dong so du: +500,000 VND. ND: NGUYEN VAN A chuyen tien. Reference: ABC123456789",
            bigText = ""
        )
        assertEquals(500_000L, reference?.amountMinor)
        assertEquals("", reference?.txId)

        // "GD" dính trong "SGD123456" không phải nhãn mã giao dịch.
        val sgd = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "Nhan 150.000 VND. ND: thanh toan SGD123456",
            bigText = ""
        )
        assertEquals(150_000L, sgd?.amountMinor)
        assertEquals("", sgd?.txId)
    }

    @Test
    fun testTxIdCandidateNeedsDigit() {
        // "Ref chuyen tien don 12": ứng viên "chuyen" không có chữ số.
        val result = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "VCB Digibank",
            text = "Bien dong so du: +500,000 VND. ND: BAN HANG. Ref chuyen tien don 12",
            bigText = ""
        )
        assertEquals(500_000L, result?.amountMinor)
        assertEquals("", result?.txId)
    }

    @Test
    fun testTxIdRealLabelsStillParse() {
        val ref = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "VCB Digibank",
            text = "Bien dong so du: +500,000 VND. ND: NGUYEN VAN A chuyen tien. Ref: VCB998877",
            bigText = ""
        )
        assertEquals("VCB998877", ref?.txId)

        val ft = BankNotificationParser.parseNotification(
            packageName = "vn.com.techcombank.bb.app",
            title = "Techcombank",
            text = "Tai khoan 1903... cong 2.500.000 d luc 09:30. Loi nhan: THANH TOAN DON HANG 88. Ref: FT263319001",
            bigText = ""
        )
        assertEquals("FT263319001", ft?.txId)
    }

    // --- Đợt 8: vân tay nội dung khi memo mặc định ---

    @Test
    fun testContentFingerprintOnlyForDefaultMemo() {
        val noMemo = BankNotificationParser.parseNotification(
            packageName = "com.vnpay.agribank",
            title = "Agribank Plus",
            text = "Agribank: +200,000VND vao TK 1500xxx luc 08:15. So du 1,200,000VND",
            bigText = ""
        )
        assertEquals("Chuyển khoản thanh toán", noMemo?.memo)
        assertEquals(64, noMemo?.contentFingerprint?.length)

        // Cùng tiền, memo mặc định, nội dung khác (số dư/giờ khác):
        // vân tay khác để dedupe không nuốt giao dịch thứ hai.
        val otherContent = BankNotificationParser.parseNotification(
            packageName = "com.vnpay.agribank",
            title = "Agribank Plus",
            text = "Agribank: +200,000VND vao TK 1500xxx luc 09:20. So du 1,400,000VND",
            bigText = ""
        )
        assertNotEquals(noMemo?.contentFingerprint, otherContent?.contentFingerprint)

        // Memo trích được thì không tính vân tay.
        val withMemo = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "TK 1234567890 | GD: +1,250,000 VND | ND: BAN 12 TO PHO | Ma GD: MB12345678",
            bigText = ""
        )
        assertEquals("BAN 12 TO PHO", withMemo?.memo)
        assertEquals("", withMemo?.contentFingerprint)
    }

    // Đợt 9: debit-phrase trong memo không giết credit thật; debit
    // thật (cụm tiền ra ngoài memo) vẫn bị chặn.
    @Test
    fun testDebitPhraseInMemoDoesNotKillCredit() {
        val credit = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "TK 1234567890 | GD: +500,000 VND | ND: rut tien tra no | Ma GD: MB12345678",
            bigText = ""
        )
        assertNotNull("Credit có memo 'rut tien' phải parse được", credit)
        assertEquals(500_000L, credit?.amountMinor)

        val credit2 = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "TK 1234567890 | GD: +500,000 VND | ND: thanh toan thanh cong tru no | Ma GD: MB87654321",
            bigText = ""
        )
        assertNotNull("Credit có memo 'thanh toan thanh cong tru' phải parse được", credit2)

        // Tiền ra thật: cụm debit nằm ngoài memo.
        val debit = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "TK 1234567890 bi tru 500,000 VND rut tien ATM. ND: nhan tien",
            bigText = ""
        )
        assertNull("Debit thật ngoài memo vẫn phải bị chặn", debit)

        val debit2 = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "Thanh toan thanh cong 500,000 VND, tru vao TK 1234567890. ND: nhan tien ban hang",
            bigText = ""
        )
        assertNull("Thanh toán trừ tiền ngoài memo vẫn phải bị chặn", debit2)
    }

    // Đợt 12: tín hiệu credit trong memo (chữ người gửi tự viết) không
    // được biến chuyển tiền đi thành tiền về.
    @Test
    fun testCreditSignalInMemoDoesNotFakeCredit() {
        assertNull(
            BankNotificationParser.parseNotification(
                packageName = "com.VCB",
                title = "VCB Digibank",
                text = "Chuyen khoan 200.000 VND thanh cong. ND: tien ve roi nhe",
                bigText = ""
            )
        )
        assertNull(
            BankNotificationParser.parseNotification(
                packageName = "com.VCB",
                title = "VCB Digibank",
                text = "Chuyen khoan 200.000 VND thanh cong. ND: nhan 500.000 VND tien hang",
                bigText = ""
            )
        )
        // Mã kiểu FT... trong memo không phải mã GD thật.
        val credit = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "TK 1234567890 | GD: +500,000 VND | ND: FT1234567890 thanh toan",
            bigText = ""
        )
        assertNotNull(credit)
        assertEquals("", credit?.txId)
    }

    // Đợt 12: cụm mơ hồ chiều / sao kê thẻ / điểm khuyến mãi không báo giả.
    @Test
    fun testAmbiguousPhrasesDoNotFakeCredit() {
        assertNull(
            BankNotificationParser.parseNotification(
                packageName = "com.VCB",
                title = "VCB Digibank",
                text = "Da chuyen 500.000 VND vao tai khoan NGUYEN VAN A thanh cong. So du: 1.000.000 VND",
                bigText = ""
            )
        )
        assertNull(
            BankNotificationParser.parseNotification(
                packageName = "com.VCB",
                title = "VCB Digibank",
                text = "Credit card statement: 5.000.000 VND due 15/01",
                bigText = ""
            )
        )
        assertNull(
            BankNotificationParser.parseNotification(
                packageName = "com.mservice.momopay",
                title = "MoMo",
                text = "Nhan ngay +500.000 diem khi mo the",
                bigText = ""
            )
        )
        assertNull(
            BankNotificationParser.parseNotification(
                packageName = "com.mservice.momopay",
                title = "MoMo",
                text = "Bạn được cộng +500.000 điểm thưởng",
                bigText = ""
            )
        )
    }

    // Đợt 12: fallback không bắt mảnh số điện thoại, ưu tiên số có đơn vị.
    @Test
    fun testFallbackSkipsPhoneFragment() {
        val result = BankNotificationParser.parseNotification(
            packageName = "com.VCB",
            title = "VCB Digibank",
            text = "Tien vao tai khoan. Lien he 0901.234.567. So tien: 500.000 VND",
            bigText = ""
        )
        assertNotNull(result)
        assertEquals(500_000L, result?.amountMinor)
    }

    // Đợt 12: txId đường custom cũng phải chứa chữ số như đường mặc định.
    @Test
    fun testCustomTxIdWithoutDigitIsDropped() {
        val customConfig = com.bridgenotibank.app.storage.CustomAppRegexConfig(
            packageName = "com.custom.bank",
            amountRegex = """tien ve\s*:\s*([0-9.]+)""",
            memoRegex = "",
            txIdRegex = ""
        )
        val result = BankNotificationParser.parseNotification(
            packageName = "com.custom.bank",
            title = "Custom Bank",
            text = "Tien ve: 500.000 Ref chuyen tien",
            bigText = "",
            customConfig = customConfig
        )
        assertNotNull(result)
        assertEquals(500_000L, result?.amountMinor)
        assertEquals("", result?.txId)
    }

    // Đợt 9: TEXT_LINES chỉ làm fallback khi bigText trống.
    @Test
    fun testNotificationTextFallback() {
        assertEquals(
            "big",
            NotificationTextFallback.resolveBigText("big", listOf("line1", "line2"))
        )
        assertEquals(
            "line1\nline2",
            NotificationTextFallback.resolveBigText("", listOf(" line1 ", "", "line2"))
        )
        assertEquals("", NotificationTextFallback.resolveBigText("", emptyList()))
    }

    // Đợt 16: memo chứa dấu phẩy không bị cắt; nhãn trường sau phẩy
    // (Ma GD/Số dư) vẫn không bị nuốt vào memo.
    @Test
    fun testMemoWithCommaKeptWhole() {
        val result = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "GD: +500,000 VND | ND: BAN HANG, CHI NHANH 2 | Ma GD: MB12345678",
            bigText = ""
        )
        assertNotNull(result)
        assertEquals("BAN HANG, CHI NHANH 2", result?.memo)
        assertEquals("MB12345678", result?.txId)

        val commaThenField = BankNotificationParser.parseNotification(
            packageName = "com.mbmobile",
            title = "MBBank",
            text = "GD: +500,000 VND. ND: BAN HANG, Ma GD: MB87654321",
            bigText = ""
        )
        assertNotNull(commaThenField)
        assertEquals("BAN HANG", commaThenField?.memo)
        assertEquals("MB87654321", commaThenField?.txId)
    }

}
