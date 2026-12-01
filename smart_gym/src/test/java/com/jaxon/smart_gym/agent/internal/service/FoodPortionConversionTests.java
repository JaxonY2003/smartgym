package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.jaxon.smart_gym.nutrition.internal.mapper.*;
import com.jaxon.smart_gym.nutrition.internal.entity.FoodServing;
import com.jaxon.smart_gym.nutrition.internal.service.FoodCatalogService;
import com.jaxon.smart_gym.profile.internal.mapper.AllergenMapper;

class FoodPortionConversionTests {
    private final FoodServingMapper servings = mock(FoodServingMapper.class);
    private final FoodCatalogService catalog = new FoodCatalogService(mock(FoodMapper.class), mock(FoodCategoryMapper.class),
            mock(FoodNutritionMapper.class), servings, mock(FoodAllergenMapper.class), mock(AllergenMapper.class), mock(com.jaxon.smart_gym.media.internal.MediaAssetService.class));

    @Test void eggsCanUsePiecesOrSynonymsAndDoNotNeedUserToKnowGrams() {
        when(servings.selectList(any())).thenReturn(List.of(row("1个", "50", "g")));
        assertEquals(0, new BigDecimal("100").compareTo(catalog.convertPortion(1L,new BigDecimal("2"),"枚").amount()));
    }
    @Test void halfServingAndExplicitVolumeUseCatalogMeasurementWithoutDensityGuessing() {
        when(servings.selectList(any())).thenReturn(List.of(row("半杯", "50", "g")));
        assertEquals(0, new BigDecimal("100").compareTo(catalog.convertPortion(1L,BigDecimal.ONE,"杯").amount()));
        when(servings.selectList(any())).thenReturn(List.of(row("1杯", "250", "ml")));
        var half = catalog.convertPortion(1L,new BigDecimal("0.5"),"杯");
        assertEquals("ml",half.unit()); assertEquals(0,new BigDecimal("125").compareTo(half.amount()));
    }
    @Test void missingOrConflictingMeasurementsAreNotSilentlyChosen() {
        when(servings.selectList(any())).thenReturn(List.of(row("1杯","250","ml"),row("1杯","300","ml")));
        assertNull(catalog.convertPortion(1L,BigDecimal.ONE,"杯"));
        assertNull(catalog.convertPortion(1L,BigDecimal.ONE,"个"));
    }
    private FoodServing row(String name,String amount,String unit) {
        var row = new FoodServing(); row.setName(name); row.setAmount(new BigDecimal(amount)); row.setUnit(unit); return row;
    }
}
