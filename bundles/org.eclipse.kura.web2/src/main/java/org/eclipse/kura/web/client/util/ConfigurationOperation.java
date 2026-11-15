/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.client.util;

import java.util.*;
import org.eclipse.kura.web.shared.model.GwtConfigurationOperationReceipt;
import org.eclipse.kura.web.shared.model.GwtConfigurationOperationReceipt.State;

/** Browser-persistent correlation only. There is deliberately no property payload or retry operation. */
public final class ConfigurationOperation {
    public enum Domain { GENERIC, DRIVER_ASSET_V1 }
    private final String id,kind,pid,factory;
    private final boolean cancellationIssued;
    private final Domain domain;
    public ConfigurationOperation(String id,String kind,String pid,String factory) {
        this(id,kind,pid,factory,false,Domain.GENERIC);
    }
    public ConfigurationOperation(String id,String kind,String pid,String factory,Domain domain) {
        this(id,kind,pid,factory,false,domain);
    }
    private ConfigurationOperation(String id,String kind,String pid,String factory,boolean cancellationIssued,Domain domain) {
        if(id==null||!id.matches("op-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                ||!("CREATE".equals(kind)||"DELETE".equals(kind))||!identifier(pid)
                ||factory==null||domain==null||("CREATE".equals(kind)?!identifier(factory):!factory.isEmpty()))
            throw new IllegalArgumentException("Invalid operation reference");
        this.id=id;this.kind=kind;this.pid=pid;this.factory=factory;this.cancellationIssued=cancellationIssued;this.domain=domain;
    }
    private static boolean identifier(String value) {
        if(value==null||value.trim().isEmpty()||value.length()>512)return false;
        for(int i=0;i<value.length();i++)if(value.charAt(i)<32||value.charAt(i)==127)return false;
        return true;
    }
    public String id(){return id;}
    public String kind(){return kind;}
    public String pid(){return pid;}
    public String factory(){return factory;}
    public Domain domain(){return domain;}
    public String encode(){return (domain==Domain.GENERIC?"2":"3")+"\n"+id+"\n"+kind+"\n"+pid+"\n"+factory+"\n"+(cancellationIssued?"1":"0")
            +(domain==Domain.GENERIC?"":"\n"+domain.name());}
    public boolean cancellationIssued(){return cancellationIssued;}
    public ConfigurationOperation markCancellationIssued() {
        if(cancellationIssued)throw new IllegalStateException("Cancellation already issued");
        return new ConfigurationOperation(id,kind,pid,factory,true,domain);
    }
    public static ConfigurationOperation decode(String value) {
        if(value==null||value.length()>1600)throw new IllegalArgumentException("Invalid operation reference");
        String[] fields=value.split("\n",-1);
        if(fields.length==5&&"1".equals(fields[0]))return new ConfigurationOperation(fields[1],fields[2],fields[3],fields[4]);
        if(fields.length==7&&"3".equals(fields[0])&&Domain.DRIVER_ASSET_V1.name().equals(fields[6])
                &&("0".equals(fields[5])||"1".equals(fields[5])))
            return new ConfigurationOperation(fields[1],fields[2],fields[3],fields[4],"1".equals(fields[5]),Domain.DRIVER_ASSET_V1);
        if(fields.length!=6||!"2".equals(fields[0])||!("0".equals(fields[5])||"1".equals(fields[5])))
            throw new IllegalArgumentException("Invalid operation reference");
        return new ConfigurationOperation(fields[1],fields[2],fields[3],fields[4],"1".equals(fields[5]),Domain.GENERIC);
    }
    public boolean matches(GwtConfigurationOperationReceipt receipt) {
        if(receipt==null||!id.equals(receipt.getOperationId())||receipt.getState()==null
                ||receipt.getCreatedFactories()==null||receipt.getUpdatedPids()==null
                ||receipt.getDeletedPids()==null||receipt.getScope()==null)return false;
        if(receipt.getState()==State.NOT_FOUND||receipt.getState()==State.CANCELLED) {
            return receipt.getCreatedFactories().isEmpty()&&receipt.getUpdatedPids().isEmpty()
                    &&receipt.getDeletedPids().isEmpty()&&receipt.getScope().isEmpty();
        }
        if(!receipt.getUpdatedPids().isEmpty()||receipt.getScope().size()!=1||!receipt.getScope().contains(pid))return false;
        if("CREATE".equals(kind))return receipt.getDeletedPids().isEmpty()
                &&receipt.getCreatedFactories().equals(Collections.singletonMap(pid,factory));
        return receipt.getCreatedFactories().isEmpty()&&receipt.getDeletedPids().size()==1&&receipt.getDeletedPids().contains(pid);
    }
    /** Explicit recovery review only. Original success/automatic acknowledgement never use this decision. */
    public boolean canAcknowledgeRecovered(GwtConfigurationOperationReceipt receipt) {
        return matches(receipt)&&receipt.getState()==State.RECOVERED&&("CREATE".equals(kind)
                ?"CURRENT_INSTANCE_READY".equals(receipt.getCurrentObservation())
                :"CURRENT_INSTANCE_ABSENT".equals(receipt.getCurrentObservation()));
    }
    public boolean canAcknowledge(GwtConfigurationOperationReceipt receipt) {
        if(!matches(receipt))return false;
        if(receipt.getState()==State.REJECTED||receipt.getState()==State.CANCELLED)return true;
        return receipt.getState()==State.CORE_COMMITTED&&("CREATE".equals(kind)
                ?"CURRENT_INSTANCE_READY".equals(receipt.getCurrentObservation())
                :"CURRENT_INSTANCE_ABSENT".equals(receipt.getCurrentObservation()));
    }
    public boolean canRequestCancellation(GwtConfigurationOperationReceipt receipt) {
        return !cancellationIssued&&matches(receipt)&&receipt.getState()==State.NOT_FOUND;
    }
    /** Only the original successful RPC may resume its volatile page continuation. */
    public boolean canContinueOriginalFlow(GwtConfigurationOperationReceipt receipt,boolean originalReplyReceived) {
        return originalReplyReceived&&receipt!=null&&receipt.getState()==State.CORE_COMMITTED&&canAcknowledge(receipt);
    }
}
