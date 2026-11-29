package com.biliaudio.app;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import javax.net.SocketFactory;
import javax.xml.parsers.DocumentBuilderFactory;

record DlnaSpeaker(String name, String id, InetAddress address, InetAddress localAddress, SocketFactory sockets,
                   Control transport, Control rendering) {
    static final String RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1";
    static final String TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:";
    private static final String RENDERING = "urn:schemas-upnp-org:service:RenderingControl:";
    private static final int XML_LIMIT = 256 * 1024;

    record Control(URI endpoint, String service) {}
    record Status(String state, int position, int duration, String track) {}
    record Position(int millis, int duration, String track) {}

    static DlnaSpeaker describe(URI location, InetAddress address, InetAddress local, SocketFactory sockets)
            throws IOException {
        Document info = xml(request(location, address, sockets, null, ""));
        String baseUrl = value(info.getDocumentElement(), "URLBase");
        URI base = baseUrl.isEmpty() ? location : location.resolve(baseUrl);
        NodeList devices = info.getElementsByTagNameNS("*", "device");
        for (int index = 0; index < devices.getLength(); index++) {
            Element device = (Element) devices.item(index);
            Element type = child(device, "deviceType");
            Element list = child(device, "serviceList");
            if (type == null || !type.getTextContent().trim().startsWith(
                    "urn:schemas-upnp-org:device:MediaRenderer:") || list == null) {
                continue;
            }
            Control transport = null;
            Control rendering = null;
            NodeList services = list.getElementsByTagNameNS("*", "service");
            for (int i = 0; i < services.getLength(); i++) {
                Element entry = (Element) services.item(i);
                String service = value(entry, "serviceType");
                String control = value(entry, "controlURL");
                boolean av = service.matches(TRANSPORT + "[0-9]+");
                if (control.isEmpty() || (!av && !service.matches(RENDERING + "[0-9]+"))) {
                    continue;
                }
                try {
                    URI endpoint = base.resolve(control);
                    checkAddress(endpoint, address);
                    if (av) {
                        transport = new Control(endpoint, service);
                    } else {
                        rendering = new Control(endpoint, service);
                    }
                } catch (IOException | IllegalArgumentException ignored) {
                    // A malformed endpoint does not make the other services unusable.
                }
            }
            if (transport != null) {
                Element label = child(device, "friendlyName");
                String name = label == null ? "" : label.getTextContent().trim();
                Element udn = child(device, "UDN");
                String id = udn == null ? "" : udn.getTextContent().trim();
                return new DlnaSpeaker(name.isEmpty() ? "音箱 " + address.getHostAddress() : name,
                        id.isEmpty() ? name + "@" + address.getHostAddress() : id,
                        address, local, sockets, transport, rendering);
            }
        }
        throw new IOException("设备没有 DLNA 播放服务。");
    }

    void setTrack(String url, String title, int duration) throws IOException {
        String metadata = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"1\" parentID=\"0\" restricted=\"1\">"
                + tag("dc:title", title) + tag("upnp:class", "object.item.audioItem.musicTrack")
                + "<res protocolInfo=\"http-get:*:audio/mp4:" + SpeakerAudio.FEATURES + "\" duration=\""
                + time(duration) + "\">" + escape(url) + "</res></item></DIDL-Lite>";
        action("SetAVTransportURI", tag("CurrentURI", url) + tag("CurrentURIMetaData", metadata));
    }

    void play() throws IOException { action("Play", tag("Speed", "1")); }
    void pause() throws IOException { action("Pause", ""); }
    void stop() throws IOException { action("Stop", ""); }

    void seek(int millis) throws IOException {
        action("Seek", tag("Unit", "REL_TIME") + tag("Target", time(millis)));
    }

    Status status() throws IOException {
        Position position = position();
        return new Status(transportState(), position.millis(), position.duration(), position.track());
    }

    Position position() throws IOException {
        Element info = action("GetPositionInfo", "");
        return new Position(millis(value(info, "RelTime")), millis(value(info, "TrackDuration")),
                value(info, "TrackURI"));
    }

    String transportState() throws IOException {
        Element transport = action("GetTransportInfo", "");
        if ("ERROR_OCCURRED".equals(value(transport, "CurrentTransportStatus"))) {
            throw new IOException("音箱无法播放这段音频。");
        }
        String state = value(transport, "CurrentTransportState");
        if (state.isEmpty()) {
            throw new IOException("音箱没有返回播放状态。");
        }
        return state;
    }

    boolean hasVolume() { return rendering != null; }

    int volume() throws IOException {
        Element result = action(rendering, "GetVolume", tag("Channel", "Master"));
        try {
            return Math.max(0, Math.min(100, Integer.parseInt(value(result, "CurrentVolume"))));
        } catch (NumberFormatException error) {
            throw new IOException("音箱未返回有效音量。", error);
        }
    }

    void setVolume(int volume) throws IOException {
        action(rendering, "SetVolume", tag("Channel", "Master")
                + tag("DesiredVolume", Integer.toString(Math.max(0, Math.min(100, volume)))));
    }

    private Element action(String name, String arguments) throws IOException {
        return action(transport, name, arguments);
    }

    private Element action(Control control, String name, String arguments) throws IOException {
        String service = control.service();
        String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>"
                + "<u:" + name + " xmlns:u=\"" + service + "\"><InstanceID>0</InstanceID>" + arguments
                + "</u:" + name + "></s:Body></s:Envelope>";
        byte[] reply = request(control.endpoint(), address, sockets, service + "#" + name, body);
        if (name.startsWith("Get")) {
            return xml(reply).getDocumentElement();
        }
        return null;
    }

    private static String tag(String key, String value) {
        return "<" + key + ">" + escape(value) + "</" + key + ">";
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String time(int millis) {
        int seconds = Math.max(0, millis) / 1000;
        return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    private static int millis(String time) {
        String[] fields = time.split(":");
        if (fields.length != 3) {
            return -1;
        }
        try {
            double seconds = Integer.parseInt(fields[0]) * 3600d + Integer.parseInt(fields[1]) * 60d
                    + Double.parseDouble(fields[2]);
            return seconds >= 0 && seconds * 1000 <= Integer.MAX_VALUE ? (int) (seconds * 1000) : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static Element child(Element parent, String name) {
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(element.getLocalName())) {
                return element;
            }
        }
        return null;
    }

    private static String value(Element parent, String name) {
        NodeList matches = parent.getElementsByTagNameNS("*", name);
        return matches.getLength() == 0 ? "" : matches.item(0).getTextContent().trim();
    }

    private static Document xml(byte[] data) throws IOException {
        String xml = new String(data, StandardCharsets.UTF_8);
        if (xml.contains("<!DOCTYPE")) {
            throw new IOException("不支持带 DTD 的音箱响应。");
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        } catch (Exception error) {
            throw new IOException("无法读取音箱响应。", error);
        }
    }

    private static void checkAddress(URI uri, InetAddress address) throws IOException {
        if (!"http".equalsIgnoreCase(uri.getScheme()) || !address.getHostAddress().equals(uri.getHost())
                || uri.getPort() > 65535 || uri.getPort() == 0 || uri.getUserInfo() != null
                || uri.getFragment() != null) {
            throw new IOException("音箱地址无效。");
        }
    }

    // DLNA uses HTTP on the selected LAN device. Use direct sockets, with no redirects or app-wide cleartext change.
    private static byte[] request(URI uri, InetAddress address, SocketFactory sockets, String action, String xml)
            throws IOException {
        checkAddress(uri, address);
        URI ascii = URI.create(uri.toASCIIString());
        int port = uri.getPort() == -1 ? 80 : uri.getPort();
        String path = ascii.getRawPath().isEmpty() ? "/" : ascii.getRawPath();
        if (ascii.getRawQuery() != null) {
            path += "?" + ascii.getRawQuery();
        }
        try (Socket socket = sockets.createSocket()) {
            socket.connect(new InetSocketAddress(address, port), 1800);
            socket.setSoTimeout(2200);
            byte[] body = xml.getBytes(StandardCharsets.UTF_8);
            OutputStream out = socket.getOutputStream();
            writeAscii(out, (action == null ? "GET " : "POST ") + path + " HTTP/1.1\r\nHost: "
                    + uri.getHost() + ":" + port + "\r\nConnection: close\r\n"
                    + (action == null ? "" : "Content-Type: text/xml; charset=\"utf-8\"\r\nSOAPAction: \""
                    + action + "\"\r\nContent-Length: " + body.length + "\r\n") + "\r\n");
            out.write(body);
            out.flush();
            InputStream in = new BufferedInputStream(socket.getInputStream());
            String[] status = line(in).split(" ", 3);
            if (status.length < 2 || !"200".equals(status[1])) {
                throw new IOException("音箱拒绝了请求。");
            }
            Map<String, String> headers = headers(in);
            if (action != null && !action.contains("#Get")) {
                return new byte[0];
            }
            try {
                if (headers.getOrDefault("transfer-encoding", "").equalsIgnoreCase("chunked")) {
                    ByteArrayOutputStream result = new ByteArrayOutputStream();
                    int size;
                    while ((size = Integer.parseInt(line(in).split(";", 2)[0].trim(), 16)) != 0) {
                        if (size < 0 || size > XML_LIMIT - result.size()) {
                            throw new IOException("音箱响应过长。");
                        }
                        result.write(read(in, size));
                        if (!line(in).isEmpty()) {
                            throw new IOException("音箱响应格式无效。");
                        }
                    }
                    return result.toByteArray();
                }
                String length = headers.get("content-length");
                return read(in, length == null ? -1 : Integer.parseInt(length));
            } catch (NumberFormatException error) {
                throw new IOException("音箱响应格式无效。", error);
            }
        }
    }

    private static byte[] read(InputStream in, int length) throws IOException {
        if (length < -1 || length > XML_LIMIT) {
            throw new IOException("音箱响应过长。");
        }
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int limit = length == -1 ? XML_LIMIT + 1 : length;
        while (result.size() < limit) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException();
            }
            int size = in.read(buffer, 0, Math.min(buffer.length, limit - result.size()));
            if (size == -1) {
                break;
            }
            result.write(buffer, 0, size);
        }
        if (result.size() > XML_LIMIT || (length >= 0 && result.size() != length)) {
            throw new IOException("音箱响应长度无效。");
        }
        return result.toByteArray();
    }

    static String line(InputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < 8192; i++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException();
            }
            int next = in.read();
            if (next == -1) {
                throw new EOFException();
            }
            if (next == '\n') {
                return new String(bytes.toByteArray(), StandardCharsets.US_ASCII);
            }
            if (next != '\r') {
                bytes.write(next);
            }
        }
        throw new IOException("HTTP 标头过长。");
    }

    static Map<String, String> headers(InputStream in) throws IOException {
        Map<String, String> headers = new HashMap<>();
        for (int i = 0; i < 64; i++) {
            String line = line(in);
            if (line.isEmpty()) {
                return headers;
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
            }
        }
        throw new IOException("HTTP 标头过多。");
    }

    static void writeAscii(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.US_ASCII));
    }
}
