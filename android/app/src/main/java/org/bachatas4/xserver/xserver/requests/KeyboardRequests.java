package org.bachatas4.xserver.xserver.requests;

import static org.bachatas4.xserver.xserver.Keyboard.KEYSYMS_PER_KEYCODE;
import static org.bachatas4.xserver.xserver.XClientRequestHandler.RESPONSE_CODE_SUCCESS;

import org.bachatas4.xserver.xconnector.XInputStream;
import org.bachatas4.xserver.xconnector.XOutputStream;
import org.bachatas4.xserver.xconnector.XStreamLock;
import org.bachatas4.xserver.xserver.Keyboard;
import org.bachatas4.xserver.xserver.XClient;
import org.bachatas4.xserver.xserver.errors.XRequestError;

import java.io.IOException;

public abstract class KeyboardRequests {
    public static void queryKeymap(XClient client, XOutputStream outputStream) throws IOException {
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte)0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(2);
            outputStream.write(client.xServer.keyboard.getKeymap());
        }
    }

    public static void getKeyboardMapping(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        int firstKeycode = inputStream.readUnsignedByte();
        int count = inputStream.readUnsignedByte();
        inputStream.skip(2);

        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(KEYSYMS_PER_KEYCODE);
            outputStream.writeShort(client.getSequenceNumber());
            // The length counts keysyms, not keycodes. Xlib sizes its table by it and then reads
            // KEYSYMS_PER_KEYCODE entries for every keycode it asked for.
            int keysymCount = count * KEYSYMS_PER_KEYCODE;
            outputStream.writeInt(keysymCount);
            outputStream.writePad(24);

            int[] keysyms = client.xServer.keyboard.keysyms;
            int first = (firstKeycode - Keyboard.MIN_KEYCODE) * KEYSYMS_PER_KEYCODE;
            for (int i = first; i < first + keysymCount; i++) {
                outputStream.writeInt(i >= 0 && i < keysyms.length ? keysyms[i] : 0);
            }
        }
    }

    public static void getModifierMapping(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte)1);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(2);
            outputStream.writePad(24);
            outputStream.writePad(8);
        }
    }
}
