package org.eclipse.kura.web.client.util;

import org.eclipse.kura.web.shared.model.RemoteIdentityRequest;
import com.google.gwt.core.client.GWT;
import com.google.gwt.storage.client.Storage;

/** Browser reference only: it neither grants authority nor retries a retained request. */
public final class RemoteIdentityRequestJournal {
    private final String key="yofc.kura.remote-csr.reference.v1:"+GWT.getModuleBaseURL();
    private Storage storage() {
        Storage value=Storage.getLocalStorageIfSupported();
        if (value==null) { throw new IllegalStateException("Request reference storage unavailable"); }
        return value;
    }
    public RemoteIdentityRequest read() {
        String value=storage().getItem(this.key);
        return value==null?null:RemoteIdentityRequest.decode(value);
    }
    public void reserve(RemoteIdentityRequest value) {
        Storage storage=storage();
        if (storage.getItem(this.key)!=null) { throw new IllegalStateException("Original request must be retained"); }
        storage.setItem(this.key,value.encode());
        if (!value.encode().equals(storage.getItem(this.key))) { throw new IllegalStateException("Request reference was not preserved"); }
    }
    public void observe(RemoteIdentityRequest before,RemoteIdentityRequest after) {
        Storage storage=storage();
        if (!before.encode().equals(storage.getItem(this.key)) || !before.id().equals(after.id())
                || !before.context().equals(after.context()) || !before.gateway().equals(after.gateway()) || !after.observed()) {
            throw new IllegalStateException("Original request changed");
        }
        storage.setItem(this.key,after.encode());
        if (!after.encode().equals(storage.getItem(this.key))) { throw new IllegalStateException("Request observation was not preserved"); }
    }
    public void acknowledgeObserved(RemoteIdentityRequest value) {
        Storage storage=storage();
        if (!value.observed() || !value.encode().equals(storage.getItem(this.key))) {
            throw new IllegalStateException("Original request must be retained");
        }
        storage.removeItem(this.key);
        if (storage.getItem(this.key)!=null) { throw new IllegalStateException("Request reference changed"); }
    }
    public void listen(Runnable changed) { listen(this.key,changed); }
    public void withLock(Runnable action,Runnable unavailable) { withLock(this.key,action,unavailable); }
    public static native String newId() /*-{
        if (!$wnd.crypto || !$wnd.crypto.randomUUID) { throw new Error('Secure request ID unavailable'); }
        return $wnd.crypto.randomUUID();
    }-*/;
    private static native void withLock(String key,Runnable action,Runnable unavailable) /*-{
        var fail=$entry(function(){unavailable.@java.lang.Runnable::run()();});
        if (!$wnd.navigator.locks) { fail();return; }
        $wnd.navigator.locks.request(key,{ifAvailable:true},$entry(function(lock){
            if (!lock) { fail();return; }
            action.@java.lang.Runnable::run()();
        }))["catch"](fail);
    }-*/;
    private static native void listen(String key,Runnable changed) /*-{
        $wnd.addEventListener('storage',$entry(function(event){
            if (event.key===null || event.key===key) { changed.@java.lang.Runnable::run()(); }
        }));
    }-*/;
}
