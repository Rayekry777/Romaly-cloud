package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.RedemptionFinancialContextRepository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialContextQuery;
import com.roamly.api.finance.RedemptionFinancialReference;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class RedemptionFinancialContextServiceTest {
    private final RedemptionFinancialContextRepository repository = mock(RedemptionFinancialContextRepository.class);
    private final RedemptionFinancialContextService service = new RedemptionFinancialContextService(repository);

    @Test void rejectsInvalidOverflowAndDuplicateReferencesBeforeQuery() {
        for (String value : new String[]{"0","-1","01","abc","9223372036854775808"}) {
            assertEquals("INVALID_REDEMPTION_REFERENCES",assertThrows(FinanceBusinessException.class,
                    () -> service.query(new RedemptionFinancialContextQuery(List.of(new RedemptionFinancialReference(value,"1"))))).code());
        }
        for (var items : List.of(List.<RedemptionFinancialReference>of(),List.of(new RedemptionFinancialReference("1","2"),
                new RedemptionFinancialReference("1","3")),IntStream.range(1,102).mapToObj(i -> new RedemptionFinancialReference(""+i,"2")).toList()))
            assertThrows(FinanceBusinessException.class,() -> service.query(new RedemptionFinancialContextQuery(items)));
        assertThrows(FinanceBusinessException.class,() -> service.query(null));
        verifyNoInteractions(repository);
    }

    @Test void sharedVoucherAndLongMaxAreValidAndInputIsCopied() {
        var source = new ArrayList<>(List.of(new RedemptionFinancialReference("9007199254740993","9223372036854775807"),
                new RedemptionFinancialReference("9223372036854775807","9223372036854775807")));
        var query = new RedemptionFinancialContextQuery(source); source.clear();
        var expected = List.of(new RedemptionFinancialContext("9007199254740993","9223372036854775807",null,false,false,false,false));
        when(repository.find(query.items())).thenReturn(expected);
        assertSame(expected,service.query(query)); assertEquals(2,query.items().size());
        assertThrows(UnsupportedOperationException.class,() -> query.items().clear());
    }
}
