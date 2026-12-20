package com.questionnaire.questionnaire_platform.dto;

// FR-13.2/13.3: compares a declared relative count (Person.additionalFacts, read-only here - no
// question collects it yet) against how many FAMILY_MEMBER rows of that group actually exist.
// Read-only report, not an enforced limit - declaredCount null means nothing was ever declared,
// which is not treated as a mismatch. matches also goes false when this group's own "do you have
// any X?" yes/no gate was answered "No" while matching family members already exist (added via
// narrative extraction, typically) - a contradiction declaredCount alone can't see, since the gate
// hides the count question (and so its declaredCount) whenever it's answered "No".
public record RelativeCountReconciliation(
        String group,
        String declaredCountFactKey,
        Integer declaredCount,
        long actualCount,
        boolean matches
) {
}
