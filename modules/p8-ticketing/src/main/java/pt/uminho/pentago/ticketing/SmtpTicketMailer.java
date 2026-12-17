package pt.uminho.pentago.ticketing;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class SmtpTicketMailer implements TicketMailer {
    private final JavaMailSender mail;private final String from;
    public SmtpTicketMailer(JavaMailSender mail,@Value("${pentago.ticketing.mail.from:bilhetes@pentago.local}") String from){this.mail=mail;this.from=from;}
    public void send(String email,String ticketId,byte[] pdf){
        try {
            var message=mail.createMimeMessage();
            var helper=new MimeMessageHelper(message,true,"UTF-8");
            helper.setFrom(from);helper.setTo(email);helper.setSubject("PentaGo — bilhete digital "+ticketId);
            helper.setText("O teu bilhete digital segue em anexo. Este envio é simulado no âmbito do protótipo PentaGo.",false);
            helper.addAttachment("bilhete-"+ticketId+".pdf",new ByteArrayResource(pdf));
            mail.send(message);
        } catch(Exception error){throw new Unavailable("Serviço de correio indisponível",error);}
    }
}
