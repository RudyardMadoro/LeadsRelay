package com.leadsrelay.iam;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Messenger CDN links are signed. Never attach a Page token or follow a redirect. */
@Component
class MessengerDownload {
    private final int maxBytes;

    MessengerDownload(@Value("${app.meta-media-max-bytes:26214400}") long maxBytes) {
        this.maxBytes=(int)Math.clamp(maxBytes,0,25L*1024*1024);
    }

    static boolean allowed(String url) {
        try {
            URI uri=URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null || uri.getRawUserInfo()!=null
                    || uri.getRawFragment()!=null || (uri.getPort()!=-1 && uri.getPort()!=443)) return false;
            String host=uri.getHost().toLowerCase(Locale.ROOT);
            return host.endsWith(".fbcdn.net") || host.endsWith(".fbsbx.com") || host.endsWith(".cdninstagram.com")
                || (host.equals("lookaside.instagram.com") && uri.getPath().startsWith("/ig_messaging_cdn/"));
        } catch (IllegalArgumentException invalid) { return false; }
    }

    static class Gone extends MetaGraphClient.GraphFailure {
        Gone() { super("Attachment expired. Ask for another copy.",false); }
    }

    MetaGraphClient.Media download(String url,String kind) {
        if (url==null || !allowed(url)) throw new MetaGraphClient.GraphFailure("Untrusted attachment location.",false);
        int limit="PROFILE".equals(kind)?Math.min(maxBytes,2*1024*1024):maxBytes;
        try {
            var request=(HttpURLConnection)URI.create(url).toURL().openConnection();
            request.setInstanceFollowRedirects(false);
            request.setConnectTimeout(4000);
            request.setReadTimeout(10000);
            try {
                int status=request.getResponseCode();
                if (status==410) throw new Gone();
                if (status!=200) throw new MetaGraphClient.GraphFailure(
                    "Attachment download unavailable.",status==429 || status>=500 || status==408);
                String mime=request.getHeaderField("Content-Type");
                if (mime==null) throw new MetaGraphClient.GraphFailure("Missing attachment type.",false);
                mime=mime.split(";",2)[0].strip().toLowerCase(Locale.ROOT);
                boolean permitted=switch(kind) {
                    case "IMAGE","STICKER","PROFILE" -> mime.startsWith("image/");
                    case "VIDEO" -> mime.startsWith("video/");
                    case "AUDIO" -> mime.startsWith("audio/");
                    case "FILE" -> true;
                    default -> false;
                };
                if (!permitted || request.getContentLengthLong()>limit)
                    throw new MetaGraphClient.GraphFailure("Disallowed attachment size or type.",false);
                try (var stream=request.getInputStream()) {
                    byte[] data=stream.readNBytes(limit+1);
                    if (data.length>limit || !MessengerMedia.validate(data,mime))
                        throw new MetaGraphClient.GraphFailure("Unsupported attachment content.",false);
                    return new MetaGraphClient.Media(data,mime,data.length,FacebookWebhookService.digest(data));
                }
            } finally { request.disconnect(); }
        } catch (IOException e) {
            throw new MetaGraphClient.GraphFailure("Messenger download interrupted.",true);
        }
    }
}
