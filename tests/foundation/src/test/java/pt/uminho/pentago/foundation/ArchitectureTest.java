package pt.uminho.pentago.foundation;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class ArchitectureTest {
    @Test
    void applicationEntryPointsDoNotDependOnOtherApplications() {
        var classes = new ClassFileImporter().importPackages("pt.uminho.pentago.app");
        for (String application : new String[]{"mobility", "account", "ingestion", "ticketing"}) {
            noClasses().that().resideInAPackage("pt.uminho.pentago.app." + application + "..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage(otherPackages(application)).check(classes);
        }
    }

    private static String[] otherPackages(String current) {
        return java.util.stream.Stream.of("mobility", "account", "ingestion", "ticketing")
                .filter(name -> !name.equals(current))
                .map(name -> "pt.uminho.pentago.app." + name + "..")
                .toArray(String[]::new);
    }
}
