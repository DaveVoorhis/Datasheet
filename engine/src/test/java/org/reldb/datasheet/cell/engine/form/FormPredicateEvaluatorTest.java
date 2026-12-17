package org.reldb.datasheet.cell.engine.form;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FormPredicateEvaluatorTest {

    @Test
    void parsesAndEvaluatesParentAndChildReferencesAcrossSyntaxes() {
        Map<String, Object> parent = new LinkedHashMap<>();
        parent.put("id", 42);
        parent.put("Order Code", "ORD-42");
        parent.put("budget", 150.5);
        parent.put("region", "EMEA");

        Map<String, Object> childMatch = new LinkedHashMap<>();
        childMatch.put("order_id", 42);
        childMatch.put("Ref Code", "ord-42");
        childMatch.put("quantity", 3);
        childMatch.put("unit_price", 25.0);
        childMatch.put("region", "EMEA");

        Map<String, Object> childMismatch = new LinkedHashMap<>();
        childMismatch.put("order_id", 99);
        childMismatch.put("Ref Code", "OTHER");
        childMismatch.put("quantity", 10);
        childMismatch.put("unit_price", 20.0);
        childMismatch.put("region", "APAC");

        // $parent.attr and bare child column + arithmetic
        FormPredicateEvaluator.CompiledPredicate p1 =
                FormPredicateEvaluator.parse("order_id == $parent.id && quantity * unit_price <= $parent.budget");
        assertEquals(Set.of("id", "budget"), p1.referencedParentFields());
        assertTrue(p1.test(childMatch, parent));
        assertFalse(p1.test(childMismatch, parent));

        // $parent.[Bracketed], $parent['Quote'], parent.dot, PARENT('fn'), CHILD('fn'), $child
        FormPredicateEvaluator.CompiledPredicate p2 = FormPredicateEvaluator.parse(
                "LOWER(CHILD('Ref Code')) == LOWER($parent.[Order Code]) "
                        + "AND $child.region == parent.region "
                        + "AND order_id = PARENT('id') "
                        + "AND $child.[Ref Code] <> 'missing'");
        assertEquals(Set.of("Order Code", "region", "id"), p2.referencedParentFields());
        assertTrue(p2.test(childMatch, parent));
        assertFalse(p2.test(childMismatch, parent));

        // $parent['...'] indexing
        FormPredicateEvaluator.CompiledPredicate p3 =
                FormPredicateEvaluator.parse("[Ref Code] != '' && LOWER([Ref Code]) == LOWER($parent['Order Code'])");
        assertEquals(Set.of("Order Code"), p3.referencedParentFields());
        assertTrue(p3.test(childMatch, parent));
    }

    @Test
    void supportsSqlStyleOperatorsLogicalPrecedenceTernaryAndBuiltins() {
        Map<String, Object> parent = Map.of(
                "minQty", 2,
                "allowedStatuses", java.util.List.of("Open", "Pending"),
                "prefix", "INV-");

        Map<String, Object> rowOk = new LinkedHashMap<>();
        rowOk.put("qty", 5);
        rowOk.put("status", "Open");
        rowOk.put("code", "INV-100");
        rowOk.put("notes", null);

        Map<String, Object> rowWrongStatus = new LinkedHashMap<>();
        rowWrongStatus.put("qty", 5);
        rowWrongStatus.put("status", "Closed");
        rowWrongStatus.put("code", "INV-100");
        rowWrongStatus.put("notes", "done");

        FormPredicateEvaluator.CompiledPredicate pred = FormPredicateEvaluator.parse(
                "qty >= $parent.minQty AND status IN ('Open', 'Pending') "
                        + "AND notes IS NULL AND status NOT IN ('Cancelled', 'Closed') "
                        + "AND code LIKE 'INV-%' AND CONTAINS(UPPER(code), '100') "
                        + "AND COALESCE(notes, 'none') == 'none' "
                        + "AND (qty > 3 ? true : false)");

        assertTrue(pred.test(rowOk, parent));
        assertFalse(pred.test(rowWrongStatus, parent));

        FormPredicateEvaluator.CompiledPredicate notNullAndNotLike = FormPredicateEvaluator.parse(
                "notes IS NOT NULL AND !(code NOT LIKE 'INV-%') AND STARTSWITH(code, $parent.prefix)");
        assertFalse(notNullAndNotLike.test(rowOk, parent));
        assertTrue(notNullAndNotLike.test(rowWrongStatus, parent));
    }

    @Test
    void rejectsMalformedOrDangerousPredicates() {
        assertThrows(IllegalArgumentException.class, () -> FormPredicateEvaluator.parse(""));
        assertThrows(IllegalArgumentException.class, () -> FormPredicateEvaluator.parse("   "));
        assertThrows(IllegalArgumentException.class, () -> FormPredicateEvaluator.validate("order_id == "));
        assertThrows(IllegalArgumentException.class, () -> FormPredicateEvaluator.validate("('unterminated"));
        assertThrows(IllegalArgumentException.class, () -> FormPredicateEvaluator.validate("status IN ('a', 'b'"));
        assertThrows(IllegalArgumentException.class, () -> FormPredicateEvaluator.validate("$parent.__proto__ == 'x'"));
        assertThrows(IllegalArgumentException.class, () -> FormPredicateEvaluator.validate("UNKNOWN_FN(id)"));
    }

    @Test
    void extractsParentFieldsAndComparesValuesSafely() {
        assertEquals(Set.of("id", "Customer Name", "min_total"),
                FormPredicateEvaluator.extractParentFields(
                        "order_id == $parent.id || cust == $parent.[Customer Name] || total >= PARENT('min_total')"));
        assertTrue(FormPredicateEvaluator.valuesEqual(10, 10.0));
        assertTrue(FormPredicateEvaluator.valuesEqual("42", 42));
        assertFalse(FormPredicateEvaluator.valuesEqual("42", 43));
    }
}
