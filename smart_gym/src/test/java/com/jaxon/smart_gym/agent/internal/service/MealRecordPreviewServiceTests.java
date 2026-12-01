package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.nutrition.internal.dto.request.MealRecordCreateRequest;
import com.jaxon.smart_gym.nutrition.internal.dto.response.*;
import com.jaxon.smart_gym.nutrition.internal.service.*;

/** 只验证抽取边界与下游请求；真实 SQL、计算及 Run 事务另见集成测试。 */
class MealRecordPreviewServiceTests {
    private static final LocalDate DATE = LocalDate.of(2026, 11, 23);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Instant SUBMITTED = Instant.parse("2026-11-23T04:00:00Z");
    private static final String CONTENT = "今天08:00早餐鸡蛋100克，牛奶200毫升";
    private final AgentModelGateway gateway = mock(AgentModelGateway.class);
    private final FoodCatalogService foods = mock(FoodCatalogService.class);
    private final NutritionService nutrition = mock(NutritionService.class);
    private final MealRecordPreviewService service = new MealRecordPreviewService(gateway, foods, nutrition, mock(com.jaxon.smart_gym.agent.internal.mapper.AgentStepMapper.class), tools.jackson.databind.json.JsonMapper.builder().build());

    @BeforeEach void setUp() {
        extracted(extraction("BREAKFAST", "TODAY", "08:00", item("鸡蛋", "100", "g")));
        when(foods.findActiveIdsByExactName(anyString())).thenReturn(List.of(71L));
        when(nutrition.previewMealRecord(any())).thenAnswer(call -> {
            MealRecordCreateRequest request = call.getArgument(0);
            var value = new MealRecordResponse.NutritionResponse(new BigDecimal("143.00"),
                    new BigDecimal("12.60"), new BigDecimal("1.10"), new BigDecimal("9.50"), BigDecimal.ZERO);
            return new MealRecordDraft(request.eatenAt(), request.mealType(), request.items().stream()
                    .map(i -> new MealRecordResponse.ItemResponse(i.foodId(), "鸡蛋", i.amount(), i.unit(), value,
                            BigDecimal.ONE, i.confirmedByUser())).toList(), value);
        });
    }

    @Test void usesStructuredExtractionWithoutHealthContextOrHistoryAndBuildsUnconfirmedRequest() {
        String answer = reply();
        assertEquals("饮食记录预览（尚未保存）\n2026-11-23T08:00+08:00 · 早餐\n- 鸡蛋 100 g · 143 kcal\n合计 143 kcal · 蛋白质 12.6 g · 碳水 1.1 g · 脂肪 9.5 g", answer);
        var prompt = ArgumentCaptor.forClass(AgentPrompt.class);
        verify(gateway).generateStructured(prompt.capture(), eq(MealRecordExtraction.class));
        assertEquals(CONTENT, prompt.getValue().userMessage());
        assertNull(prompt.getValue().context());
        assertTrue(prompt.getValue().history().isEmpty());
        assertTrue(prompt.getValue().systemPrompt().contains("不输出 ID、营养数值"));
        var request = capturedRequest();
        assertEquals("AGENT", request.inputSource());
        assertNull(request.note());
        assertEquals(71L, request.items().getFirst().foodId());
        assertFalse(request.items().getFirst().confirmedByUser());
        verify(nutrition, never()).createMealRecord(anyLong(), any());
        verify(foods).findActiveIdsByExactName("鸡蛋");
        verifyNoMoreInteractions(gateway, foods, nutrition);
    }

    @ParameterizedTest @ValueSource(strings = {"BREAKFAST", " lunch ", "dinner", "SNACK"})
    void supportsEveryMealTypeAndNormalizesCase(String meal) {
        extracted(extraction(meal, null, "08:00", item("鸡蛋", "100", " G ")));
        assertTrue(reply().contains("尚未保存"));
        assertEquals(meal.trim().toUpperCase(Locale.ROOT), capturedRequest().mealType());
        assertEquals("g", capturedRequest().items().getFirst().unit());
    }

    @ParameterizedTest @NullAndEmptySource @ValueSource(strings = {" ", "OTHER", "早饭"})
    void missingOrInvalidMealTypeAsksWithoutQueryingFood(String meal) {
        extracted(extraction(meal, "TODAY", "08:00", item("鸡蛋", "100", "g")));
        assertTrue(reply().contains("这是早餐"));
        verifyNoInteractions(foods, nutrition);
    }

    static Stream<Arguments> validDates() { return Stream.of(
            Arguments.of(null, "2026-11-23"), Arguments.of("", "2026-11-23"),
            Arguments.of(" TODAY ", "2026-11-23"), Arguments.of("YESTERDAY", "2026-11-22"),
            Arguments.of("2024-02-29", "2024-02-29")); }
    @ParameterizedTest @MethodSource("validDates")
    void resolvesSupportedDates(String date, String expected) {
        extracted(extraction("BREAKFAST", date, "08:00", item("鸡蛋", "100", "g")));
        reply(); assertEquals(LocalDate.parse(expected), capturedRequest().eatenAt().toLocalDate());
    }

    static Stream<Arguments> invalidTimes() { return Stream.of(
            Arguments.of("UNRESOLVED", "08:00"), Arguments.of("明天", "08:00"),
            Arguments.of("2026-02-30", "08:00"), Arguments.of("2025-02-29", "08:00"),
            Arguments.of("0999-12-31", "08:00"), Arguments.of("2026-1-01", "08:00"),
            Arguments.of("2026-11-24", "08:00"), Arguments.of("TODAY", "12:01"),
            Arguments.of("TODAY", "24:00"), Arguments.of("TODAY", "08:60"),
            Arguments.of("TODAY", "8:00"), Arguments.of("TODAY", "08:00:00"),
            Arguments.of("TODAY", null), Arguments.of("TODAY", "")); }
    @ParameterizedTest @MethodSource("invalidTimes")
    void invalidMissingOrFutureTimesAskBeforeAnyFoodAccess(String date, String time) {
        extracted(extraction("BREAKFAST", date, time, item("鸡蛋", "100", "g")));
        assertTrue(reply().contains("已发生的具体进食时间"));
        verifyNoInteractions(foods, nutrition);
    }

    static Stream<Arguments> dstTimes() { return Stream.of(
            Arguments.of("2026-03-08", "02:30"), Arguments.of("2026-11-01", "01:30")); }
    @ParameterizedTest @MethodSource("dstTimes")
    void ambiguousOrNonexistentDstLocalTimeRequiresRepair(String date, String time) {
        extracted(extraction("SNACK", date, time, item("鸡蛋", "100", "g")));
        assertTrue(service.prepareReply(CONTENT, DATE, ZoneId.of("America/New_York"), SUBMITTED).contains("具体进食时间"));
        verifyNoInteractions(foods, nutrition);
    }

    @Test void localMidnightUsesSuppliedZoneAndAllowsExactSubmissionInstant() {
        extracted(extraction("SNACK", "TODAY", "00:30", item("鸡蛋", "100", "g")));
        service.prepareReply(CONTENT, DATE, ZONE, Instant.parse("2026-11-22T16:30:00Z"));
        assertEquals(Instant.parse("2026-11-22T16:30:00Z"), capturedRequest().eatenAt().toInstant());
    }

    @ParameterizedTest @NullAndEmptySource @ValueSource(strings = {" ", "伪造食物", "鸡蛋（煎）"})
    void absentOrHallucinatedNamesNeverReachCatalog(String name) {
        extracted(extraction("BREAKFAST", "TODAY", "08:00", item(name, "100", "g")));
        assertTrue(reply().contains("具体名称")); verifyNoInteractions(foods, nutrition);
    }
    @Test void nullItemAndOverlongNameRequireRepair() {
        extracted(new MealRecordExtraction("BREAKFAST", "TODAY", "08:00", Arrays.asList((MealRecordExtraction.Item)null)));
        assertTrue(reply().contains("具体名称"));
        extracted(extraction("BREAKFAST", "TODAY", "08:00", item("蛋".repeat(129), "100", "g")));
        assertTrue(service.prepareReply("蛋".repeat(129), DATE, ZONE, SUBMITTED).contains("具体名称"));
        verifyNoInteractions(foods, nutrition);
    }

    @ParameterizedTest @NullAndEmptySource @ValueSource(strings = {"kg", "克", "l"})
    void doesNotGuessConversionsForUnsupportedUnits(String unit) {
        extracted(extraction("BREAKFAST", "TODAY", "08:00", item("鸡蛋", "1", unit)));
        assertTrue(reply().contains("请补充")); verifyNoInteractions(foods, nutrition);
    }

    @ParameterizedTest @NullSource @ValueSource(strings = {"0", "-1", "0.0009", "5000.001", "100000000000000000000", "1.0001"})
    void rejectsMissingOutOfRangeOrOverPreciseAmounts(String amount) {
        extracted(extraction("BREAKFAST", "TODAY", "08:00", item("鸡蛋", amount, "g")));
        assertTrue(reply().contains("有效份量")); verifyNoInteractions(foods, nutrition);
    }
    @ParameterizedTest @ValueSource(strings = {"0.001", "5000", "100.0000", "1E+3", "123.456"})
    void acceptsBoundaryAmountsAndInsignificantTrailingZeros(String amount) {
        extracted(extraction("BREAKFAST", "TODAY", "08:00", item("鸡蛋", amount, "g")));
        assertTrue(reply().contains("尚未保存"));
        assertEquals(new BigDecimal(amount), capturedRequest().items().getFirst().amount());
    }

    @ParameterizedTest @ValueSource(ints = {0, 11})
    void rejectsEmptyOrTooManyItems(int size) {
        extracted(new MealRecordExtraction("BREAKFAST", "TODAY", "08:00", Collections.nCopies(size, item("鸡蛋", "100", "g"))));
        assertTrue(reply().contains("最多 10 项")); verifyNoInteractions(foods, nutrition);
    }
    @Test void acceptsTenItemsAndPreservesOrderAndMl() {
        var values = new ArrayList<>(Collections.nCopies(9, item("鸡蛋", "100", "g")));
        values.add(item("牛奶", "200", " ML "));
        extracted(new MealRecordExtraction("BREAKFAST", "TODAY", "08:00", values));
        when(foods.findActiveIdsByExactName("牛奶")).thenReturn(List.of(72L));
        reply(); var inputs = capturedRequest().items();
        assertEquals(10, inputs.size()); assertEquals(72L, inputs.getLast().foodId());
        assertEquals("ml", inputs.getLast().unit());
        assertTrue(inputs.stream().noneMatch(MealRecordCreateRequest.Item::confirmedByUser));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void malformedStructuredOutputIsGatewayFailure(boolean missingItems) {
        extracted(missingItems ? new MealRecordExtraction("BREAKFAST", "TODAY", "08:00", null) : null);
        var error = assertThrows(BusinessException.class, this::reply);
        assertEquals("AGENT_OUTPUT_INVALID", error.getCode()); assertEquals(HttpStatus.BAD_GATEWAY, error.getStatus());
        verifyNoInteractions(foods, nutrition);
    }
    @ParameterizedTest @ValueSource(ints = {0, 2})
    void zeroOrAmbiguousMatchesNeverCalculateOrPickFirst(int size) {
        when(foods.findActiveIdsByExactName("鸡蛋")).thenReturn(size == 0 ? List.of() : List.of(71L, 72L));
        assertTrue(reply().contains(size == 0 ? "未找到" : "多个同名条目")); verifyNoInteractions(nutrition);
    }
    @ParameterizedTest @CsvSource({"FOOD_NOT_FOUND,已不可用", "FOOD_UNIT_NOT_SUPPORTED,不支持所填单位"})
    void catalogChangesDuringPreviewBecomeRepairMessages(String code, String message) {
        doThrow(new BusinessException(code, "食物数据变化", HttpStatus.NOT_FOUND)).when(nutrition).previewMealRecord(any());
        assertTrue(reply().contains(message)); verify(nutrition, never()).createMealRecord(anyLong(), any());
    }
    @Test void unexpectedCalculationFailurePropagates() {
        var error = new BusinessException("DB_FAILURE", "计算失败", HttpStatus.INTERNAL_SERVER_ERROR);
        doThrow(error).when(nutrition).previewMealRecord(any());
        assertSame(error, assertThrows(BusinessException.class, this::reply));
    }
    @Test void modelFailurePropagatesWithoutFoodQueries() {
        var error = new BusinessException("AGENT_MODEL_TIMEOUT", "模型超时", HttpStatus.GATEWAY_TIMEOUT);
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenThrow(error);
        assertSame(error, assertThrows(BusinessException.class, this::reply)); verifyNoInteractions(foods, nutrition);
    }

    @Test void naturalPortionIsLookedUpAndExplainedInsteadOfAskingForGrams() {
        extracted(extraction("BREAKFAST", "TODAY", "08:00", item("鸡蛋", "2", "个")));
        when(foods.convertPortion(71L, new BigDecimal("2"), "个")).thenReturn(
                new FoodCatalogService.PortionConversion(new BigDecimal("100"), "g", "1个", new BigDecimal("50"), BigDecimal.ONE));
        var result = (MealRecordPreviewService.Ready) service.prepare(CONTENT, DATE, ZONE, SUBMITTED);
        assertEquals(new BigDecimal("100"), capturedRequest().items().getFirst().amount());
        assertTrue(result.draft().portionNotes().getFirst().contains("1个 ≈ 50g"));
        verify(nutrition, never()).createMealRecord(anyLong(), any());
    }

    @Test void unsupportedPortionAsksOnlyForMissingItemAndKeepsState() {
        extracted(extraction("BREAKFAST", "TODAY", "08:00", item("鸡蛋", "2", "个")));
        var result = (MealRecordPreviewService.NeedsClarification) service.prepare(CONTENT, DATE, ZONE, SUBMITTED);
        assertTrue(result.message().contains("唯一份量"));
        assertEquals("鸡蛋", result.pending().extraction().items().getFirst().foodName());
        verifyNoInteractions(nutrition);
    }

    @Test void partialTimeReplyRetainsMealAndFoodsAndAnchorsOriginalDate() {
        extracted(extraction("BREAKFAST", "TODAY", null, item("鸡蛋", "100", "g")));
        var missing = (MealRecordPreviewService.NeedsClarification) service.prepare(CONTENT, DATE, ZONE, SUBMITTED);
        extracted(new MealRecordExtraction(null, null, "08:00", List.of()));
        service.prepare("08:00", DATE.plusDays(1), ZONE, SUBMITTED.plusSeconds(86400), missing.pending());
        assertEquals("BREAKFAST", capturedRequest().mealType());
        assertEquals(DATE, capturedRequest().eatenAt().toLocalDate());
    }

    @Test void correctingOneAmountPreservesOtherItems() {
        var pending = new MealRecordPreviewService.Pending(new MealRecordExtraction("BREAKFAST", DATE.toString(), "08:00",
                List.of(item("鸡蛋", "100", "g"), item("牛奶", "1", "杯"))));
        extracted(new MealRecordExtraction(null,null,null,List.of(item("牛奶", "300", "ml"))));
        service.prepare("300ml", DATE, ZONE, SUBMITTED, pending);
        var items = capturedRequest().items();
        assertEquals(2, items.size()); assertEquals("ml", items.getLast().unit());
        assertEquals(new BigDecimal("300"), items.getLast().amount());
    }

    @Test void explicitNewMealDoesNotReusePreviousTimeOrFood() {
        var pending = new MealRecordPreviewService.Pending(extraction("BREAKFAST", "2026-11-22", "08:00", item("鸡蛋", "100", "g")));
        extracted(new MealRecordExtraction("LUNCH", "TODAY", null, List.of(item("牛奶", "300", "ml")), true));
        var missing = (MealRecordPreviewService.NeedsClarification) service.prepare("重新记录午餐牛奶300ml", DATE, ZONE, SUBMITTED, pending);
        assertNull(missing.pending().extraction().timeText());
        assertEquals(1, missing.pending().extraction().items().size());
        assertEquals("牛奶", missing.pending().extraction().items().getFirst().foodName());
    }

    private void extracted(MealRecordExtraction value) { when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(value); }
    private String reply() { return service.prepareReply(CONTENT, DATE, ZONE, SUBMITTED); }
    private MealRecordCreateRequest capturedRequest() {
        var captor = ArgumentCaptor.forClass(MealRecordCreateRequest.class);
        verify(nutrition).previewMealRecord(captor.capture()); return captor.getValue();
    }
    private MealRecordExtraction extraction(String meal, String date, String time, MealRecordExtraction.Item item) {
        return new MealRecordExtraction(meal, date, time, List.of(item));
    }
    private MealRecordExtraction.Item item(String name, String amount, String unit) {
        return new MealRecordExtraction.Item(name, amount == null ? null : new BigDecimal(amount), unit);
    }
}
