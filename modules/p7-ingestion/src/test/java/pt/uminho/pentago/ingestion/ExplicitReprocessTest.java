package pt.uminho.pentago.ingestion;
import java.nio.file.Path;
import java.util.Map;
import org.apache.camel.ProducerTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
class ExplicitReprocessTest {
    @TempDir Path temp;
    @Test void refusesMissingOriginalBeforeRequestOrProposalMutation(){
        var db=mock(JdbcTemplate.class);var tx=mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(call->((TransactionCallback<?>)call.getArgument(0)).doInTransaction(mock(TransactionStatus.class)));
        when(db.queryForMap(anyString(),any(Object[].class))).thenReturn(Map.of("feed_id","cp","state","PENDING","artifact",temp.resolve("missing.zip").toString()));
        var pipeline=new ProgrammedPipeline(db,tx,mock(ProducerTemplate.class),temp);
        assertThatThrownBy(()->pipeline.reprocess("old-op","gestor","Perfil atual")).isInstanceOf(IllegalStateException.class).hasMessageContaining("Original indisponível");
        verify(db,never()).update(anyString(),any(Object[].class));
    }
    @Test void failedOperationCannotBypassAnExistingProposal(){
        var db=mock(JdbcTemplate.class);var tx=mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(call->((TransactionCallback<?>)call.getArgument(0)).doInTransaction(mock(TransactionStatus.class)));
        when(db.queryForMap(anyString(),any(Object[].class))).thenReturn(Map.of("feed_id","ave","state","FAILED"));
        when(db.queryForObject(startsWith("SELECT COUNT(*) FROM import_operation"),eq(Long.class),eq("ave"))).thenReturn(1L);
        var pipeline=new ProgrammedPipeline(db,tx,mock(ProducerTemplate.class),temp);
        assertThatThrownBy(()->pipeline.reprocess("old-op","gestor","Repetição explícita"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("Já existe uma proposta");
        verify(db,never()).update(anyString(),any(Object[].class));
    }
}
