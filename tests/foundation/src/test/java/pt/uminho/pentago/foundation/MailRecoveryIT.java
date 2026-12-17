package pt.uminho.pentago.foundation;

import java.nio.file.*;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;
import static org.assertj.core.api.Assertions.*;

/** Exercises the native Mailpit dump/restore script used for the TLS migration. */
class MailRecoveryIT {
 @TempDir Path temp;
 @Test void preservesMailBodiesAndAttachmentsAcrossTlsStorageMigration()throws Exception {
  String image="axllent/mailpit@sha256:1c0beb8db617aa61841cfcbb166529a6c246f606059038e3b0bf08d609fbfb3d";
  try(var original=new GenericContainer<>(image).withEnv("MP_DATABASE","/tmp/mailpit.db").withExposedPorts(1025,8025).waitingFor(Wait.forHttp("/livez").forPort(8025))) {
   original.start();var sender=new JavaMailSenderImpl();sender.setHost(original.getHost());sender.setPort(original.getMappedPort(1025));
   var message=sender.createMimeMessage();var helper=new org.springframework.mail.javamail.MimeMessageHelper(message,true,"UTF-8");helper.setFrom("fixture@pentago.local");helper.setTo("fixture@example.test");helper.setSubject("Recovery fixture");helper.setText("Synthetic body preserved");helper.addAttachment("fixture.pdf",new org.springframework.core.io.ByteArrayResource("synthetic-pdf".getBytes()));sender.send(message);
   assertThat(original.execInContainer("/mailpit","dump","/tmp/export","--database","/tmp/mailpit.db").getExitCode()).isZero();
   String path=original.execInContainer("sh","-c","find /tmp/export -type f | head -1").getStdout().strip();assertThat(path).isNotBlank();
   original.copyFileFromContainer(path,temp.resolve("message.eml").toString());
   String yaml=Files.readString(Path.of(System.getProperty("pentago.root"),"infrastructure/kubernetes/base/resources.yaml"));String restore=null;var json=new tools.jackson.databind.ObjectMapper();
   for(String document:yaml.split("(?m)^---\\s*$")){var item=json.readTree(document);if("Deployment".equals(item.path("kind").asString())&&"mailpit".equals(item.path("metadata").path("name").asString()))restore=item.path("spec").path("template").path("spec").path("initContainers").get(0).path("command").get(2).asString();}
   assertThat(restore).isNotBlank();
   String command=restore+"\n/mailpit dump /tmp/recovered --database /mail/mailpit.db\necho RECOVERY_COMPLETE\nsleep 120\n";
   try(var recovered=new GenericContainer<>(image).withNetworkMode("none").withTmpFs(java.util.Map.of("/mail","rw,uid=10001,gid=10001,mode=0700"))
     .withCreateContainerCmdModifier(cmd->cmd.withEntrypoint("/bin/sh").withUser("10001:10001"))
     .withCopyFileToContainer(MountableFile.forHostPath(temp.resolve("message.eml").toString(),0444),"/artifacts/mailpit-upgrade/message.eml")
     .withCommand("-ec",command).waitingFor(Wait.forLogMessage(".*RECOVERY_COMPLETE.*",1).withStartupTimeout(Duration.ofSeconds(45)))) {
    recovered.start();var state=recovered.execInContainer("sh","-c","test -f /mail/.imported && cat /tmp/recovered/*");
    assertThat(state.getExitCode()).isZero();assertThat(state.getStdout()).contains("Recovery fixture","Synthetic body preserved","fixture.pdf");
    var restored=new jakarta.mail.internet.MimeMessage(jakarta.mail.Session.getInstance(new java.util.Properties()),new java.io.ByteArrayInputStream(state.getStdout().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    var multipart=(jakarta.mail.Multipart)restored.getContent();boolean attachment=false;
    for(int i=0;i<multipart.getCount();i++)if("fixture.pdf".equals(multipart.getBodyPart(i).getFileName())){
     assertThat(multipart.getBodyPart(i).getInputStream().readAllBytes()).isEqualTo("synthetic-pdf".getBytes());attachment=true;
    }
    assertThat(attachment).isTrue();
    System.out.println("Backup evidence: native Mailpit archive restored body/attachment into persistent storage; no external messages");
   }
  }
 }
}
