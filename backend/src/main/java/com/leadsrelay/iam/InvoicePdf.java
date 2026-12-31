package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.util.List;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;

final class InvoicePdf {
    static byte[] receipt(JsonNode data) throws IOException {
        try(var doc=new PDDocument(); var output=new ByteArrayOutputStream()) {
            var writer=new InvoicePdf(doc);
            try {
                writer.newPage();
                writer.line("LeadsRelay   /   PAYMENT RECEIPT   /   "+data.get("environment").asText(),18);
                for(String field:List.of("business","invoice","reference","method","paid"))
                    writer.line(field.toUpperCase(java.util.Locale.ROOT)+"    "+data.path(field).asText(),12);
                writer.line("RECEIVED    "+data.get("currency").asText()+" "+BillingStore.money(data.get("amount").decimalValue()),16);
            } finally { if(writer.stream!=null) writer.stream.close(); }
            doc.save(output);
            return output.toByteArray();
        }
    }
    static byte[] render(JsonNode invoice,List<JsonNode> payments,List<JsonNode> adjustments) throws IOException {
        try(var doc=new PDDocument(); var output=new ByteArrayOutputStream()) {
            var writer=new InvoicePdf(doc);
            try {
                writer.newPage();
                writer.line(invoice.get("issuer").asText(),15);
                writer.line("INVOICE   "+invoice.get("number").asText()+"     /     "+invoice.get("status").asText(),19);
                writer.line("Issued "+date(invoice,"issued")+"      Due "+date(invoice,"due"),11);
                writer.line("Bill to",13);
                var profile=invoice.get("profile");
                for(String key:List.of("legalName","tradingName","email","address","country","taxId","registration"))
                    if(!profile.path(key).asText("").isBlank()) writer.line(key+"   "+profile.get(key).asText(),11);
                writer.line(invoice.get("description").asText(),14);
                writer.line(date(invoice,"period_start")+" to "+date(invoice,"period_end")+"     /     "+invoice.get("currency").asText(),11);
                for(String key:List.of("subtotal","discount","tax","total","credit","paid","balance"))
                    writer.line(key.toUpperCase(java.util.Locale.ROOT)+"    "+BillingStore.money(invoice.path(key).decimalValue()),key.equals("balance")?15:11);
                for(var payment:payments) writer.line(payment.get("payment_date").asText()+"    "+payment.get("reference").asText()+"    "+payment.get("amount"),10);
                for(var row:adjustments) writer.line(row.get("kind").asText()+"    "+row.get("id").asText()+"    "+row.get("amount"),10);
            } finally { if(writer.stream!=null) writer.stream.close(); }
            doc.save(output);
            return output.toByteArray();
        }
    }
    private static String date(JsonNode row,String key) { return BillingStore.time(row,key).toLocalDate().toString(); }
    private final PDDocument doc;
    private final PDFont font=new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private PDPageContentStream stream;
    private int y;
    private InvoicePdf(PDDocument doc) { this.doc=doc; }
    private void newPage() throws IOException {
        if(stream!=null) stream.close();
        var page=new PDPage(PDRectangle.A4);
        doc.addPage(page);
        stream=new PDPageContentStream(doc,page); y=785;
    }
    private void line(String value,int size) throws IOException {
        String text=value.replaceAll("[^ -~\\u00a1-\\u00ff]","?");
        while(!text.isEmpty()) {
            if(y<60) newPage();
            int n=Math.min(90,text.length());
            while(n>1 && font.getStringWidth(text.substring(0,n))*size>480000) n--;
            stream.beginText(); stream.setFont(font,size); stream.newLineAtOffset(52,y);
            stream.showText(text.substring(0,n)); stream.endText();
            text=text.substring(n); y-=size+10;
        }
    }
}
