/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.shared.model;

import java.util.*;
import com.google.gwt.user.client.rpc.IsSerializable;

/** Correlation metadata only; never configuration values or a business-health assertion. */
public class GwtConfigurationOperationReceipt implements IsSerializable {
    public enum State { NOT_FOUND, RESERVED, REJECTED, CORE_COMMITTED, UNKNOWN, RECOVERED, CANCELLED }
    private String operationId;
    private State state;
    private Map<String,String> createdFactories=new HashMap<>();
    private List<String> updatedPids=new ArrayList<>(),deletedPids=new ArrayList<>(),scope=new ArrayList<>();
    private String rejection;
    private String currentObservation="NOT_CHECKED";
    public GwtConfigurationOperationReceipt() { }
    public String getOperationId(){return operationId;}
    public void setOperationId(String value){operationId=value;}
    public State getState(){return state;}
    public void setState(State value){state=value;}
    public Map<String,String> getCreatedFactories(){return createdFactories;}
    public void setCreatedFactories(Map<String,String> value){createdFactories=new HashMap<>(value);}
    public List<String> getUpdatedPids(){return updatedPids;}
    public void setUpdatedPids(Collection<String> value){updatedPids=new ArrayList<>(value);}
    public List<String> getDeletedPids(){return deletedPids;}
    public void setDeletedPids(Collection<String> value){deletedPids=new ArrayList<>(value);}
    public List<String> getScope(){return scope;}
    public void setScope(Collection<String> value){scope=new ArrayList<>(value);}
    public String getRejection(){return rejection;}
    public void setRejection(String value){rejection=value;}
    public String getCurrentObservation(){return currentObservation;}
    public void setCurrentObservation(String value){currentObservation=value;}
}
