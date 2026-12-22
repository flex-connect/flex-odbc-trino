package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TrinoSqlTextTest {
    @Test
    void splitsTopLevelSemicolonsOnly() {
        assertEquals(
            List.of("select 1", "select 2"),
            TrinoSqlText.split(" select 1 ; select 2 ; "));
        assertEquals(
            List.of("select ';' as x -- ; comment", "select \"a;b\" from t"),
            TrinoSqlText.split("select ';' as x -- ; comment\n; select \"a;b\" from t"));
        assertEquals(
            List.of("select 1 /* ; */"),
            TrinoSqlText.split("select 1 /* ; */"));
    }

    @Test
    void countsMarkersOutsideLiteralsAndComments() {
        assertEquals(2, TrinoSqlText.markerCount("select ?, ?"));
        assertEquals(0, TrinoSqlText.markerCount("select '?', \"?\" -- ?\n /* ? */"));
        assertEquals(1, TrinoSqlText.markerCount("select ? from t where x = '??'"));
    }

    @Test
    void rewritesEscapeClause() throws Exception {
        assertEquals(
            "select name from customers where name like 'a%' ESCAPE '\\'",
            TrinoSqlText.translate(
                "select name from customers where name like 'a%' {escape '\\'}"));
        assertEquals(
            "select name from customers where name like 'A!%' ESCAPE '!'",
            TrinoSqlText.translate(
                "select name from customers where name like 'A!%' {ESCAPE '!'}"));
    }

    @Test
    void leavesEscapesInsideLiteralsAndCommentsAlone() throws Exception {
        assertEquals(
            "select '{escape ''c''}' as x -- {escape 'c'}",
            TrinoSqlText.translate("select '{escape ''c''}' as x -- {escape 'c'}"));
    }

    @Test
    void rejectsCallAndGuidEscapes() {
        BackendException call = assertThrows(
            BackendException.class,
            () -> TrinoSqlText.translate("call {call my_proc(?)}"));
        assertEquals("HYC00", call.sqlState());

        BackendException resultCall = assertThrows(
            BackendException.class,
            () -> TrinoSqlText.translate("{? = call my_proc(?)}"));
        assertEquals("HYC00", resultCall.sqlState());

        BackendException guid = assertThrows(
            BackendException.class,
            () -> TrinoSqlText.translate(
                "select {guid '01234567-89ab-cdef-0123-456789abcdef'}"));
        assertEquals("HYC00", guid.sqlState());
    }

    @Test
    void prepareTranslatesEveryStatement() throws Exception {
        assertEquals(
            "select 1; select 2 ESCAPE '!'",
            TrinoSqlText.prepare("select 1; select 2 {escape '!'}"));
    }
}
