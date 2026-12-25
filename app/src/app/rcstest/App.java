package app.rcstest;

import android.app.Application;

public class App extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Bridge.init(this);
        Notes.init(this);
    }
}
