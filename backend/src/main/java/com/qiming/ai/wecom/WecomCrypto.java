package com.qiming.ai.wecom;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WecomCrypto {

    private WecomCrypto() {
    }

    public static String sha1(String... parts) {
        try {
            Arrays.sort(parts);
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest(String.join("", parts).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("签名失败", e);
        }
    }

    public static boolean verify(String token, String timestamp, String nonce, String encrypt, String signature) {
        if (signature == null || encrypt == null) {
            return false;
        }
        return sha1(token, timestamp, nonce, encrypt).equalsIgnoreCase(signature);
    }

    public static String decrypt(String encodingAesKey, String encrypted) {
        try {
            byte[] key = Base64.getDecoder().decode(encodingAesKey + "=");
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(Arrays.copyOfRange(key, 0, 16)));
            byte[] original = cipher.doFinal(Base64.getDecoder().decode(encrypted));
            int pad = original[original.length - 1] & 0xFF;
            byte[] content = Arrays.copyOfRange(original, 0, original.length - pad);
            int msgLen = ((content[16] & 0xFF) << 24) | ((content[17] & 0xFF) << 16)
                    | ((content[18] & 0xFF) << 8) | (content[19] & 0xFF);
            return new String(content, 20, msgLen, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("企微消息解密失败，请检查 EncodingAESKey", e);
        }
    }

    public static String receiveId(String encodingAesKey, String encrypted) {
        try {
            byte[] key = Base64.getDecoder().decode(encodingAesKey + "=");
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(Arrays.copyOfRange(key, 0, 16)));
            byte[] original = cipher.doFinal(Base64.getDecoder().decode(encrypted));
            int pad = original[original.length - 1] & 0xFF;
            byte[] content = Arrays.copyOfRange(original, 0, original.length - pad);
            int msgLen = ((content[16] & 0xFF) << 24) | ((content[17] & 0xFF) << 16)
                    | ((content[18] & 0xFF) << 8) | (content[19] & 0xFF);
            return new String(content, 20 + msgLen, content.length - 20 - msgLen, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 回调 XML 是否为合法 XML（含 Encrypt 节点前的格式校验）：非法 XML 返回 400，让企微按失败重试而不是当成功吞掉
     */
    public static boolean isValidXml(String xml) {
        if (xml == null || xml.isBlank()) {
            return false;
        }
        try {
            javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            javax.xml.parsers.DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
                @Override
                public void error(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException {
                    throw e;
                }

                @Override
                public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException {
                    throw e;
                }
            });
            builder.parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static String extract(String xml, String tag) {
        if (xml == null) {
            return null;
        }
        Pattern cdata = Pattern.compile("<" + tag + ">\\s*<!\\[CDATA\\[(.*?)\\]\\]>\\s*</" + tag + ">", Pattern.DOTALL);
        Matcher m = cdata.matcher(xml);
        if (m.find()) {
            return m.group(1);
        }
        Pattern plain = Pattern.compile("<" + tag + ">(.*?)</" + tag + ">", Pattern.DOTALL);
        Matcher p = plain.matcher(xml);
        return p.find() ? p.group(1).trim() : null;
    }
}
