package dev.flexconnect.odbc.view;

import dev.flexconnect.odbc.proto.OperationStatus;
import dev.flexconnect.odbc.proto.Page;
import dev.flexconnect.odbc.proto.Result;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ResponseFactoryTest {
    @Test
    void operationRepliesCarryAnExplicitStatus() {
        assertEquals(
            OperationStatus.OPERATION_STATUS_SUCCESS,
            ResponseFactory.success(7).getStatus());
        assertEquals(
            OperationStatus.OPERATION_STATUS_SUCCESS,
            ResponseFactory.successWithPage(7, Page.getDefaultInstance()).getStatus());
        assertEquals(
            OperationStatus.OPERATION_STATUS_SUCCESS,
            ResponseFactory.successWithResult(7, Result.getDefaultInstance()).getStatus());
        assertEquals(
            OperationStatus.OPERATION_STATUS_ERROR,
            ResponseFactory.failure("HY000", "boom").getStatus());
    }
}
