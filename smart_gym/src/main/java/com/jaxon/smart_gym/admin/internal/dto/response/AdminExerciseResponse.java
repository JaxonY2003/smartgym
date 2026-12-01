package com.jaxon.smart_gym.admin.internal.dto.response;

import java.util.List;

public record AdminExerciseResponse(
        long id, String name, String englishName, String description, String difficulty,
        Integer defaultRestSeconds, String instructions, List<String> contraindications,
        String status, boolean agentPlanEligible, boolean reviewReady, String reviewStatus,
        List<ReviewIssue> reviewIssues, List<MuscleLink> muscles, List<EquipmentLink> equipment) {

    public record ReviewIssue(String code, String message) {}
    public record MuscleLink(long muscleGroupId, String name, String status, String muscleRole) {}
    public record EquipmentLink(long equipmentId, String name, String category, String status,
            boolean required, Integer requiredQuantity) {}
}
