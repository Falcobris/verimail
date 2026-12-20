package com.verimail.server.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.verimail.server.model.ExtractedCode;
import java.util.List;
import org.junit.jupiter.api.Test;

class HeuristicCodeExtractionServiceTest {

    private final HeuristicCodeExtractionService extractor = new HeuristicCodeExtractionService();

    @Test
    void recognizesCodeNextToRussianKeyword() {
        ExtractedCode result = extractor.extract(
                "Код подтверждения",
                "Ваш код подтверждения: 482913. Никому не сообщайте его.",
                null);
        assertNotNull(result);
        assertEquals("482913", result.code());
        assertEquals("high", result.confidence());
    }

    @Test
    void recognizesCodeBeforeKeyword() {
        ExtractedCode result = extractor.extract(
                "Вход в аккаунт",
                "482913 — ваш код подтверждения. Он действует 10 минут.",
                null);
        assertNotNull(result);
        assertEquals("482913", result.code());
    }

    @Test
    void recognizesEnglishEmails() {
        ExtractedCode result = extractor.extract(
                "Your verification code",
                "Your verification code is 738291. It expires in 10 minutes.",
                null);
        assertNotNull(result);
        assertEquals("738291", result.code());
        assertEquals("high", result.confidence());
    }

    @Test
    void joinsCodeSplitBySpaceOrHyphen() {
        assertEquals("482913", extractor.extract(null, "Код: 482 913", null).code());
        assertEquals("482913", extractor.extract(null, "Your code: 482-913", null).code());
        assertEquals("482913", extractor.extract(null, "Код: 48-29-13", null).code());
    }

    @Test
    void recognizesAlphanumericCode() {
        ExtractedCode result = extractor.extract(
                "Confirm your email",
                "Your confirmation code is A7B9C2. Do not share it.",
                null);
        assertNotNull(result);
        assertEquals("A7B9C2", result.code());
    }

    @Test
    void extractsCodeFromHtmlWhenTextPartIsMissing() {
        String html = "<html><body><p>Здравствуйте!</p><p>Ваш код для входа:</p>"
                + "<h1 style=\"color:#333\">551204</h1><p>Спасибо!</p></body></html>";
        ExtractedCode result = extractor.extract("Код входа", null, html);
        assertNotNull(result);
        assertEquals("551204", result.code());
    }

    @Test
    void doesNotConfusePhoneWithCode() {
        ExtractedCode result = extractor.extract(
                "Поддержка",
                "Позвоните нам: +7 (999) 123-45-67. Ваш код подтверждения: 445566.",
                null);
        assertNotNull(result);
        assertEquals("445566", result.code());
    }

    @Test
    void doesNotConfuseOrderNumberWithCode() {
        ExtractedCode result = extractor.extract(
                "Заказ №12345678 оформлен",
                "Спасибо! Номер вашего заказа 12345678. Ваш код подтверждения: 654321.",
                null);
        assertNotNull(result);
        assertEquals("654321", result.code());
    }

    @Test
    void doesNotTreatDigitsInUrlAsCode() {
        ExtractedCode result = extractor.extract(
                "Подтвердите почту",
                "Перейдите по ссылке https://example.com/verify?token=123456 чтобы подтвердить адрес.",
                null);
        assertNull(result);
    }

    @Test
    void returnsNullWhenNoCodePresent() {
        assertNull(extractor.extract(
                "Ваш заказ доставлен",
                "Заказ №12345 доставлен курьером. Спасибо за покупку!",
                null));
        assertNull(extractor.extract(
                "Новости",
                "© 2024 Компания. Все права защищены.",
                null));
    }

    @Test
    void bareSixDigitCodeIsMediumConfidence() {
        ExtractedCode result = extractor.extract("Example", "123456", null);
        assertNotNull(result);
        assertEquals("123456", result.code());
        assertEquals("medium", result.confidence());
    }

    @Test
    void doesNotTakeYearFromDateAsCode() {
        ExtractedCode result = extractor.extract(
                "Вы создали пароль для приложения в аккаунте TestUser",
                "ВЫ СОЗДАЛИ ПАРОЛЬ ДЛЯ ПРИЛОЖЕНИЯ В АККАУНТЕ TESTUSER\n"
                        + "20.12.2026 14:35\nIP 203.0.113.1 • Москва\n"
                        + "После этого обязательно смените пароль",
                null);
        assertNull(result);
    }

    @Test
    void acceptsYearDirectlyNextToCodeKeyword() {
        ExtractedCode result = extractor.extract(null, "Ваш код: 2026", null);
        assertNotNull(result);
        assertEquals("2026", result.code());
        assertEquals("high", result.confidence());
    }

    @Test
    void dateInEmailDoesNotHideRealCode() {
        ExtractedCode result = extractor.extract(
                null,
                "Сегодня 20.12.2026 ваш код подтверждения: 445566",
                null);
        assertNotNull(result);
        assertEquals("445566", result.code());
    }

    @Test
    void isoDateAndDateWithMonthNameAreNotCodes() {
        assertNull(extractor.extract(
                null,
                "Пароль изменён 2026-12-20. Ваш код придёт отдельно.",
                null));
        assertNull(extractor.extract(
                null,
                "Пароль изменён 20 декабря 2026 г. Подробности в письме.",
                null));
    }

    @Test
    void htmlToTextStripsTagsAndDecodesEntities() {
        String text = HeuristicCodeExtractionService.htmlToText("<p>Код:&nbsp;<b>123456</b> &amp; спасибо</p>");
        assertTrue(text.matches("(?s).*Код:\\s*123456 & спасибо.*"), "получено: " + text);
    }

    @Test
    void extractDomainsCollectsSenderAndLinkDomains() {
        List<String> domains = extractor.extractDomains(
                List.of("noreply@github.com", "support@mail.github.com"),
                "Откройте https://github.com/settings и https://example.org/docs",
                "<a href=\"https://www.github.com/login\">Войти</a>");
        assertTrue(domains.contains("github.com"));
        assertTrue(domains.contains("mail.github.com"));
        assertTrue(domains.contains("example.org"));
        assertTrue(!domains.contains("www.github.com"));
    }
}
