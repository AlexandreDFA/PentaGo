package pt.uminho.pentago.ticketing;

import java.io.ByteArrayOutputStream;
import java.util.*;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.lowagie.text.*;
import com.lowagie.text.pdf.PdfWriter;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import java.net.URI;

/** Generates a self-contained PDF with a QR code; no card or session data is printed. */
@Component
public class TicketPdf {
    @Value("${pentago.ticketing.public-base-url:http://localhost:18080}")
    private String publicBaseUrl="http://localhost:18080";
    static String qrLink(String base,String purchase){
        URI uri=URI.create(base.strip());
        if(!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost()==null || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null)
            throw new IllegalArgumentException("URL pública PentaGo inválida");
        if(purchase==null||!purchase.matches("[A-Za-z0-9_.:-]{1,80}"))throw new IllegalArgumentException("Identificador de compra inválido");
        return base.strip().replaceAll("/+$","")+"/#bilhetes?compra="+java.net.URLEncoder.encode(purchase,java.nio.charset.StandardCharsets.UTF_8);
    }
    private static String stopName(Object stop){
        if(stop instanceof Map<?,?> m)return Objects.toString(m.get("nome"),Objects.toString(m.get("name"),"Paragem"));
        return Objects.toString(stop,"Paragem");
    }
    private static String time(Object value){
        try{return java.time.Instant.parse(value.toString()).atZone(java.time.ZoneId.of("Europe/Lisbon")).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));}
        catch(RuntimeException e){return Objects.toString(value,"");}
    }
    public byte[] render(Map<String,Object> ticket){
        try {
            var out=new ByteArrayOutputStream();
            var document=new Document(PageSize.A4,48,48,48,48);
            PdfWriter.getInstance(document,out);document.open();
            var title=FontFactory.getFont(FontFactory.HELVETICA_BOLD,20);
            document.add(new Paragraph("PentaGo — Bilhete digital",title));
            document.add(new Paragraph("Protótipo académico. Aquisição e pagamento simulados.",FontFactory.getFont(FontFactory.HELVETICA,9)));
            document.add(Chunk.NEWLINE);
            String id=ticket.get("id_bilhete").toString(),purchase=ticket.get("id_compra").toString();
            document.add(new Paragraph("Bilhete: "+id));
            document.add(new Paragraph("Compra: "+purchase));
            document.add(new Paragraph("Valor: "+ticket.get("valor")+" "+ticket.get("moeda")));
            document.add(new Paragraph("Emitido: "+ticket.getOrDefault("criado_em","")));
            document.add(Chunk.NEWLINE);
            document.add(new Paragraph("Itinerário",FontFactory.getFont(FontFactory.HELVETICA_BOLD,13)));
            @SuppressWarnings("unchecked")var journey=(Map<String,Object>)ticket.get("percurso");
            Object segments=journey==null?null:journey.get("segmentos");
            if(segments instanceof java.util.List<?> list)for(Object item:list){
                if(item instanceof Map<?,?> segment){
                    document.add(new Paragraph("• "+Objects.toString(segment.get("modo"),"Transporte")
                        +(segment.get("linha")==null?"":" "+segment.get("linha"))
                        +" — "+stopName(segment.get("paragem_partida"))+" → "+stopName(segment.get("paragem_chegada"))
                        +" ("+time(segment.get("partida"))+" – "+time(segment.get("chegada"))+")"));
                }
            }
            document.add(Chunk.NEWLINE);
            byte[] qr=qr(qrLink(publicBaseUrl,purchase));
            var image=Image.getInstance(qr);image.scaleToFit(150,150);
            document.add(image);
            document.add(new Paragraph("SEM VALIDADE COMERCIAL. O QR abre a consulta autenticada do bilhete; não valida o embarque.",FontFactory.getFont(FontFactory.HELVETICA,9)));
            document.close();return out.toByteArray();
        } catch(Exception error){throw new IllegalStateException("Não foi possível gerar o bilhete",error);}
    }
    private byte[] qr(String content)throws DocumentException{
        try {
            BitMatrix matrix=new QRCodeWriter().encode(content,BarcodeFormat.QR_CODE,300,300);
            var out=new ByteArrayOutputStream();MatrixToImageWriter.writeToStream(matrix,"PNG",out);return out.toByteArray();
        } catch(Exception error){throw new DocumentException(error);}
    }
}
