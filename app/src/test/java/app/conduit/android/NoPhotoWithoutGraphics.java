package app.conduit.android;

import android.graphics.Bitmap;
import android.os.Handler;
import android.view.PixelCopy;
import android.view.Window;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowPixelCopy;
import org.robolectric.shadows.ShadowView;

/**
 * Without GraphicsMode.NATIVE a test draws nothing, and Robolectric's photograph of a window throws. Here it
 * fails the way it can on a phone; with real graphics it is taken. Java, as it hides a static method.
 */
@Implements(PixelCopy.class)
public class NoPhotoWithoutGraphics extends ShadowPixelCopy {
    @Implementation
    protected static void request(Window source, Bitmap dest, PixelCopy.OnPixelCopyFinishedListener listener, Handler listenerThread) {
        if (ShadowView.useRealGraphics()) ShadowPixelCopy.request(source, null, dest, listener, listenerThread);
        else listener.onPixelCopyFinished(PixelCopy.ERROR_UNKNOWN);
    }
}
