package org.eclipse.kura.web.shared.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The exact native stack members and revisions paired with the displayed views. */
public final class GwtCloudStackConfiguration implements Serializable {
    private static final long serialVersionUID=1L;
    private String factoryPid;
    private String rootPid;
    private List<GwtConfigComponent> configurations=new ArrayList<>();
    private Map<String,String> revisions=new HashMap<>();
    public GwtCloudStackConfiguration() { }
    public String getFactoryPid(){return this.factoryPid;}
    public void setFactoryPid(String value){this.factoryPid=value;}
    public String getRootPid(){return this.rootPid;}
    public void setRootPid(String value){this.rootPid=value;}
    public List<GwtConfigComponent> getConfigurations(){
        List<GwtConfigComponent> result=new ArrayList<>();
        for(GwtConfigComponent value:this.configurations)result.add(new GwtConfigComponent(value));
        return result;
    }
    public void setConfigurations(List<GwtConfigComponent> values){
        this.configurations=new ArrayList<>();
        if(values!=null)for(GwtConfigComponent value:values)this.configurations.add(new GwtConfigComponent(value));
    }
    public Map<String,String> getRevisions(){return new HashMap<>(this.revisions);}
    public void setRevisions(Map<String,String> values){this.revisions=values==null?new HashMap<>():new HashMap<>(values);}
}
