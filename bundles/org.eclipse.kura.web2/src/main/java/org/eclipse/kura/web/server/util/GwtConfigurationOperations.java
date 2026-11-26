/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.util;

import java.util.*;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.*;
import org.eclipse.kura.configuration.ConfigurationRevisionService.Rejected;
import org.eclipse.kura.configuration.ConfigurationRevisionService.Reason;
import org.eclipse.kura.web.shared.*;
import org.eclipse.kura.web.shared.model.GwtConfigurationOperationReceipt;
import org.eclipse.kura.web.shared.model.GwtConfigurationOperationReceipt.State;
import org.osgi.framework.*;
import org.osgi.service.component.runtime.ServiceComponentRuntime;

/** Receipt reads are independent of CM/providers. Current-instance inspection is a separate explicit read. */
public final class GwtConfigurationOperations {
    private GwtConfigurationOperations() { }

    public static void validateId(String id) throws GwtKuraException {
        if(id==null||!id.matches("op-[0-9a-f-]{36}"))throw invalid();
        try { if(!UUID.fromString(id.substring(3)).toString().equals(id.substring(3)))throw invalid(); }
        catch(IllegalArgumentException malformed) { throw invalid(); }
    }

    public static GwtConfigurationOperationReceipt read(String id) throws GwtKuraException {
        validateId(id);
        ConfigurationOperationReceiptService service=receiptService();
        try {
            return convert(id,service.getOperationReceipt(id));
        }
        catch(KuraException|RuntimeException uncertain) { throw unknown(); }
    }

    public static GwtConfigurationOperationReceipt cancel(String id) throws GwtKuraException {
        validateId(id);
        ConfigurationOperationReceiptService service=receiptService();
        try {
            return convert(id,service.cancelUnreservedOperation(id));
        } catch(Rejected rejected) { throw new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT); }
        catch(KuraException|RuntimeException uncertain) { throw unknown(); }
    }

    private static ConfigurationOperationReceiptService receiptService() throws GwtKuraException {
        try { return ServiceLocator.getInstance().getService(ConfigurationOperationReceiptService.class); }
        catch(GwtKuraException|RuntimeException unavailable) { throw new GwtKuraException(GwtKuraErrorCode.OPERATION_NOT_SUPPORTED); }
    }

    private static GwtConfigurationOperationReceipt convert(String id,ConfigurationOperationReceiptService.Receipt receipt)
            throws GwtKuraException {
        if(receipt==null||!id.equals(receipt.operationId()))throw unknown();
        var result=new GwtConfigurationOperationReceipt();result.setOperationId(id);
        result.setState(State.valueOf(receipt.state().name()));result.setCreatedFactories(receipt.createdFactories());
        result.setUpdatedPids(receipt.updatedPids());result.setDeletedPids(receipt.deletedPids());
        result.setScope(receipt.scope());result.setRejection(receipt.rejection());return result;
    }

    public static GwtConfigurationOperationReceipt inspect(String id) throws GwtKuraException {
        GwtConfigurationOperationReceipt receipt=read(id);
        if(receipt.getState()!=State.CORE_COMMITTED&&receipt.getState()!=State.RECOVERED)return receipt;
        receipt.setCurrentObservation("UNAVAILABLE");
        // Only the ordinary, single-PID factory lifecycle is reconciled here. Other domain plans keep their gate.
        if(!receipt.getUpdatedPids().isEmpty()||receipt.getScope().size()!=1)return receipt;
        boolean creation=receipt.getCreatedFactories().size()==1&&receipt.getDeletedPids().isEmpty();
        boolean deletion=receipt.getCreatedFactories().isEmpty()&&receipt.getDeletedPids().size()==1;
        if(!creation&&!deletion)return receipt;
        String pid=creation?receipt.getCreatedFactories().keySet().iterator().next():receipt.getDeletedPids().get(0);
        if(!receipt.getScope().contains(pid))return receipt;
        try {
            var locator=ServiceLocator.getInstance();
            var revisions=locator.getService(ConfigurationRevisionService.class);
            var context=FrameworkUtil.getBundle(GwtConfigurationOperations.class).getBundleContext();
            var runtime=locator.getService(ServiceComponentRuntime.class);
            if(creation) {
                var current=revisions.readRevisionView(pid);
                if(current==null||current.configuration()==null||!receipt.getCreatedFactories().get(pid).equals(
                        current.configuration().getConfigurationProperties().get("service.factoryPid")))return receipt;
                receipt.setCurrentObservation(FactoryActivationObserver.await(context,runtime,pid,1)
                        ?"CURRENT_INSTANCE_READY":"NOT_READY");
            } else {
                boolean absent=false;
                try { revisions.readRevisionView(pid); }
                catch(Rejected missing) { if(missing.getReason()!=Reason.NOT_FOUND)throw missing;absent=true; }
                receipt.setCurrentObservation(absent&&noRegisteredInstance(context,runtime,pid)
                        ?"CURRENT_INSTANCE_ABSENT":"NOT_READY");
            }
        } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch(Exception unavailable) { /* Keep the independent Core receipt and a non-reconciling observation. */ }
        return receipt;
    }

    private static boolean noRegisteredInstance(BundleContext context,ServiceComponentRuntime runtime,String pid)
            throws InvalidSyntaxException {
        ServiceReference<?>[] references=context.getAllServiceReferences(null,GwtServerUtil.configurationPidFilter(pid));
        if(references!=null)for(ServiceReference<?> reference:references)
            if(pid.equals(reference.getProperty(ConfigurationService.KURA_SERVICE_PID)))return false;
        for(var description:runtime.getComponentDescriptionDTOs()) {
            for(var component:runtime.getComponentConfigurationDTOs(description)) {
                if(component.properties!=null&&pid.equals(component.properties.get(ConfigurationService.KURA_SERVICE_PID)))return false;
            }
        }
        return true;
    }

    private static GwtKuraException invalid(){return new GwtKuraException(GwtKuraErrorCode.ILLEGAL_ARGUMENT);}
    private static GwtKuraException unknown(){return new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_OUTCOME_UNKNOWN);}
}
