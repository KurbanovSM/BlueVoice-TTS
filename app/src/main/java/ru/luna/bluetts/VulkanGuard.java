package ru.luna.bluetts;

/** Crash recovery for an experimental native driver; one durable marker per utterance, not per graph/step. */
final class VulkanGuard {
    enum Start {OK,BLOCKED,STORAGE_ERROR}
    interface Store { boolean pending(); boolean blocked(); boolean write(boolean pending,boolean blocked); }
    private final Store store;
    private boolean running,blocked;
    VulkanGuard(Store store) {
        this.store=store;
        try {
            blocked=store.pending()||store.blocked();
            // A pending marker means the previous process did not return from its native run.
            if(blocked&&!store.write(false,true))blocked=true;
        } catch(RuntimeException e) {blocked=true;}
    }
    synchronized boolean blocked(){return blocked;}
    synchronized Start begin() {
        if(blocked||running)return Start.BLOCKED;
        try {if(!store.write(true,false)){blocked=true;return Start.STORAGE_ERROR;}}
        catch(RuntimeException e){blocked=true;return Start.STORAGE_ERROR;}
        running=true;return Start.OK;
    }
    synchronized void finish() {
        if(!running)return;
        running=false;
        try {if(!store.write(false,false))blocked=true;}catch(RuntimeException e){blocked=true;}
    }
    /** Must be an explicit user mode re-selection; never clear while a native run is outstanding. */
    synchronized boolean retry() {
        if(running)return false;
        try {if(store.write(false,false)){blocked=false;return true;}}
        catch(RuntimeException ignored){}
        blocked=true;return false;
    }
}
