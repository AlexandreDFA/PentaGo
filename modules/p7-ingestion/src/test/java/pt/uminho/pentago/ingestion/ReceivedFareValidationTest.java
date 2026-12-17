package pt.uminho.pentago.ingestion;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import pt.uminho.pentago.ingestion.validation.FareExtensionValidator;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReceivedFareValidationTest {
    @TempDir Path temp;
    @Test void validatesAreaSetsFromTheReceivedArchiveWithoutReadingCanonicalTables() throws Exception {
        var writes=new ArrayList<String>();
        var db=mock(JdbcTemplate.class,call->{
            if(call.getMethod().getName().startsWith("query"))throw new AssertionError("Leitura de outro filtro");
            if(call.getMethod().getName().equals("update"))writes.add(call.getArgument(0));
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(call);
        });
        var validator=new FareExtensionValidator(db);
        validator.validateArchive("operation",archive("known"));
        assertThat(writes).noneMatch(sql->sql.contains("INSERT INTO candidate_validation_issue"));
        assertThat(writes).anyMatch(sql->sql.contains("candidate_preparation_audit"));
        writes.clear();
        validator.validateArchive("operation",archive("missing"));
        assertThat(writes).anyMatch(sql->sql.contains("INSERT INTO candidate_validation_issue"));
        assertThat(writes).noneMatch(sql->sql.contains("INSERT INTO validation_issue"));
    }
    private Path archive(String area) throws Exception {
        Path target=temp.resolve(area+".zip");
        var files=Map.of("areas.txt","area_id,area_name\nknown,Área\n",
            "area_set_elements.txt","area_set_id,area_id\nset,"+area+"\n",
            "fare_leg_rules.txt","leg_group_id,contains_area_set_id,fare_product_id\nleg,set,product\n");
        try(var zip=new ZipOutputStream(Files.newOutputStream(target))){for(var file:files.entrySet()){
            zip.putNextEntry(new ZipEntry(file.getKey()));zip.write(file.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
        }}return target;
    }
}
