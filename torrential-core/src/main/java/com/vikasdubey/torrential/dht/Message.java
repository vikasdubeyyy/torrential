package com.vikasdubey.torrential.dht;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BList;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.BValue;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.bencode.BencodeException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * A KRPC message (BEP 5): a bencoded dictionary that is a query, a response, or an error.
 *
 * <p>Every message carries a transaction ID, which the sender picks and the reply echoes.
 * Queries name a method and carry arguments. Responses carry a result dictionary.
 *
 * @param transactionId the ID that ties a reply to its query
 * @param kind query, response, or error
 * @param method the method name, for queries only; {@code null} otherwise
 * @param body the arguments for a query, the result for a response, or {@code null} for an error
 * @param errorCode the error code, for errors only
 * @param errorText the error text, for errors only
 * @param observedAddress for responses: the address the replier saw the query come from, in compact
 *        form (BEP 42's {@code ip} key), or {@code null}. It is how a node learns its external address.
 */
public record Message(byte[] transactionId, Kind kind, String method, BDict body, int errorCode, String errorText,
        byte[] observedAddress) {

    public enum Kind { QUERY, RESPONSE, ERROR }

    public Message {
        transactionId = transactionId.clone();
        observedAddress = observedAddress == null ? null : observedAddress.clone();
    }

    public Message(byte[] transactionId, Kind kind, String method, BDict body, int errorCode, String errorText) {
        this(transactionId, kind, method, body, errorCode, errorText, null);
    }

    /** Returns a copy, so callers cannot change this message. */
    @Override
    public byte[] observedAddress() {
        return observedAddress == null ? null : observedAddress.clone();
    }

    /** This message with the sender's view of the receiver's address attached. */
    public Message withObservedAddress(byte[] compactAddress) {
        return new Message(transactionId, kind, method, body, errorCode, errorText, compactAddress);
    }

    /** Returns a copy, so callers cannot change this message. */
    @Override
    public byte[] transactionId() {
        return transactionId.clone();
    }

    public static Message query(byte[] transactionId, String method, BDict arguments) {
        return new Message(transactionId, Kind.QUERY, method, arguments, 0, null);
    }

    public static Message response(byte[] transactionId, BDict result) {
        return new Message(transactionId, Kind.RESPONSE, null, result, 0, null);
    }

    public static Message error(byte[] transactionId, int code, String text) {
        return new Message(transactionId, Kind.ERROR, null, null, code, text);
    }

    /** Encodes the message as one bencoded dictionary, ready to send as a UDP datagram. */
    public byte[] encode() {
        BDict message = switch (kind) {
            case QUERY -> new BDict(Map.of(
                    "t", new BString(transactionId),
                    "y", text("q"),
                    "q", text(method),
                    "a", body));
            case RESPONSE -> observedAddress == null
                    ? new BDict(Map.of(
                            "t", new BString(transactionId),
                            "y", text("r"),
                            "r", body))
                    : new BDict(Map.of(
                            "t", new BString(transactionId),
                            "y", text("r"),
                            "r", body,
                            "ip", new BString(observedAddress)));
            case ERROR -> new BDict(Map.of(
                    "t", new BString(transactionId),
                    "y", text("e"),
                    "e", new BList(List.of(new BInteger(errorCode), text(errorText)))));
        };
        return Bencode.encode(message);
    }

    /**
     * Parses a datagram. Returns empty for anything that is not a well-formed KRPC message, so a
     * stray or hostile packet is ignored rather than causing an error.
     */
    public static Optional<Message> decode(byte[] data) {
        try {
            if (!(Bencode.decode(data) instanceof BDict root)) {
                return Optional.empty();
            }
            byte[] transactionId = bytesOf(root.entries().get("t"));
            String type = textOf(root.entries().get("y"));
            if (transactionId == null || type == null) {
                return Optional.empty();
            }
            return switch (type) {
                case "q" -> {
                    String method = textOf(root.entries().get("q"));
                    BDict args = dictOf(root.entries().get("a"));
                    yield method == null || args == null
                            ? Optional.empty()
                            : Optional.of(query(transactionId, method, args));
                }
                case "r" -> {
                    BDict result = dictOf(root.entries().get("r"));
                    byte[] ip = bytesOf(root.entries().get("ip"));
                    boolean plausible = ip != null && (ip.length == 6 || ip.length == 18);
                    yield result == null
                            ? Optional.empty()
                            : Optional.of(response(transactionId, result).withObservedAddress(plausible ? ip : null));
                }
                case "e" -> {
                    if (root.entries().get("e") instanceof BList list && list.items().size() >= 2
                            && list.items().get(0) instanceof BInteger code) {
                        String text = textOf(list.items().get(1));
                        yield Optional.of(error(transactionId, (int) code.value(), text == null ? "" : text));
                    }
                    yield Optional.empty();
                }
                default -> Optional.empty();
            };
        } catch (BencodeException malformed) {
            return Optional.empty();
        }
    }

    private static BString text(String value) {
        return new BString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] bytesOf(BValue value) {
        return value instanceof BString string ? string.bytes() : null;
    }

    private static String textOf(BValue value) {
        return value instanceof BString string ? new String(string.bytes(), StandardCharsets.UTF_8) : null;
    }

    private static BDict dictOf(BValue value) {
        return value instanceof BDict dict ? dict : null;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Message other
                && kind == other.kind
                && Arrays.equals(transactionId, other.transactionId)
                && Objects.equals(method, other.method)
                && Objects.equals(body, other.body)
                && errorCode == other.errorCode
                && Objects.equals(errorText, other.errorText)
                && Arrays.equals(observedAddress, other.observedAddress);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(transactionId) * 31 + kind.hashCode();
    }

    @Override
    public String toString() {
        return "Message[" + kind + (method == null ? "" : " " + method) + "]";
    }
}
