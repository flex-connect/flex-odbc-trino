package dev.flexconnect.odbc.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QueryNormalizerTest {
    @Test
    void queryNormalizerFoldsOnlyCaseAndWhitespace() {
        assertEquals(
            "select name from customers",
            QueryNormalizer.normalize("SELECT   Name FROM Customers"));
        // The fold lowercases but does not rewrite a bracketed identifier to a
        // double-quoted one: it is a comparison fold, not a dialect (ADR 0017).
        assertEquals(
            "select [name] from t",
            QueryNormalizer.normalize("select [Name] from t"));
    }
}
