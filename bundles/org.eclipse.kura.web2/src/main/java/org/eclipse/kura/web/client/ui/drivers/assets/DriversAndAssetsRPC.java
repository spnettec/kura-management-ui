/*******************************************************************************
 * Copyright (c) 2017, 2025 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Eurotech
 *******************************************************************************/
package org.eclipse.kura.web.client.ui.drivers.assets;

import java.util.Collections;
import java.util.List;

import org.eclipse.kura.web.client.ui.EntryClassUi;
import org.eclipse.kura.web.client.util.FailureHandler;
import org.eclipse.kura.web.client.util.ConfigurationBaseline;
import org.eclipse.kura.web.client.util.ConfigurationOperationsUi;
import org.eclipse.kura.web.shared.GwtKuraException;
import org.eclipse.kura.web.shared.GwtKuraErrorCode;
import org.eclipse.kura.web.shared.model.GwtChannelOperationResult;
import org.eclipse.kura.web.shared.model.GwtChannelRecord;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import org.eclipse.kura.web.shared.model.GwtDriversAndAssetsInfo;
import org.eclipse.kura.web.shared.model.GwtXSRFToken;
import org.eclipse.kura.web.shared.service.GwtDriverAndAssetService;
import org.eclipse.kura.web.shared.service.GwtDriverAndAssetServiceAsync;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenService;
import org.eclipse.kura.web.shared.service.GwtSecurityTokenServiceAsync;

import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.rpc.AsyncCallback;
import com.google.gwt.user.client.rpc.StatusCodeException;
import com.google.gwt.user.client.Timer;

public final class DriversAndAssetsRPC {

    private DriversAndAssetsRPC() {
    }

    private static final GwtDriverAndAssetServiceAsync gwtDriverAssetService = GWT
            .create(GwtDriverAndAssetService.class);
    private static final GwtSecurityTokenServiceAsync gwtXSRFService = GWT.create(GwtSecurityTokenService.class);

    public static void loadDriverAndAssetInfo(final Callback<GwtDriversAndAssetsInfo> callback) {
        if(ConfigurationOperationsUi.hasPending()) {
            EntryClassUi.hideWaitModal();
            ConfigurationOperationsUi.init();
            return;
        }
        EntryClassUi.showWaitModal();
        gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {

            @Override
            public void onFailure(Throwable ex) {
                EntryClassUi.hideWaitModal();
                FailureHandler.handle(ex);
            }

            @Override
            public void onSuccess(GwtXSRFToken result) {
                gwtDriverAssetService.getDriverAndAssetInfo(result, new AsyncCallback<GwtDriversAndAssetsInfo>() {

                    @Override
                    public void onFailure(Throwable ex) {
                        EntryClassUi.hideWaitModal();
                        FailureHandler.handle(ex);
                    }

                    @Override
                    public void onSuccess(GwtDriversAndAssetsInfo result) {
                        EntryClassUi.hideWaitModal();
                        callback.onSuccess(result);
                    }
                });
            }
        });
    }

    public static void loadCurrentConfiguration(String pid, Callback<GwtConfigComponent> callback,
            ErrorCallback<Throwable> errorCallback) {
        EntryClassUi.showWaitModal();
        gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override
            public void onFailure(Throwable error) { baselineUnavailable(error, errorCallback); }
            @Override
            public void onSuccess(GwtXSRFToken token) {
                readCurrentConfiguration(token, pid, callback, errorCallback, 0);
            }
        });
    }

    private static void readCurrentConfiguration(GwtXSRFToken token, String pid,
            Callback<GwtConfigComponent> callback, ErrorCallback<Throwable> errorCallback, int attempt) {
        gwtDriverAssetService.getDriverAndAssetInfo(token, new AsyncCallback<GwtDriversAndAssetsInfo>() {
            @Override
            public void onFailure(Throwable error) { baselineUnavailable(error, errorCallback); }
            @Override
            public void onSuccess(GwtDriversAndAssetsInfo info) {
                GwtConfigComponent current = info == null ? null
                        : ConfigurationBaseline.select(pid, info.getComponentConfigurations());
                if (current != null) {
                    EntryClassUi.hideWaitModal();
                    callback.onSuccess(current);
                } else if (attempt < 10) {
                    new Timer() {
                        @Override public void run() {
                            readCurrentConfiguration(token, pid, callback, errorCallback, attempt + 1);
                        }
                    }.schedule(200);
                } else {
                    baselineUnavailable(null, errorCallback);
                }
            }
        });
    }

    private static void baselineUnavailable(Throwable cause, ErrorCallback<Throwable> errorCallback) {
        // The write already returned success. Failure to obtain a fresh editing
        // view must not turn into another write or label that write UNKNOWN.
        Throwable failure = new GwtKuraException(GwtKuraErrorCode.CONFIGURATION_CONFLICT);
        if (cause instanceof StatusCodeException) {
            int status = ((StatusCodeException) cause).getStatusCode();
            if (status == 401 || status == 403) { failure = cause; }
        }
        EntryClassUi.hideWaitModal();
        if (errorCallback != null) { errorCallback.onError(failure); }
        FailureHandler.handle(failure);
    }

    public static void updateConfiguration(final GwtConfigComponent config, final Callback<GwtConfigComponent> callback) {
        updateConfiguration(config, Collections.emptyList(), callback);
    }

    static void updateConfiguration(GwtConfigComponent config, List<String> removedChannels,
            Callback<GwtConfigComponent> callback) {
        EntryClassUi.showWaitModal();
        gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {

            @Override
            public void onFailure(Throwable ex) {
                EntryClassUi.hideWaitModal();
                FailureHandler.handle(ex);
            }

            @Override
            public void onSuccess(GwtXSRFToken result) {
                AsyncCallback<Void> updateResult = new AsyncCallback<Void>() {

                    @Override
                    public void onFailure(Throwable ex) {
                        EntryClassUi.hideWaitModal();
                        FailureHandler.handleConfigurationWriteFailure(ex);
                    }

                    @Override
                    public void onSuccess(Void ignored) {
                        readCurrentConfiguration(result, config.getComponentId(), callback, null, 0);
                    }
                };
                if (removedChannels.isEmpty()) {
                    gwtDriverAssetService.updateDriverOrAssetConfiguration(result, config, updateResult);
                } else {
                    gwtDriverAssetService.updateAssetConfiguration(result, config, removedChannels, updateResult);
                }
            }
        });
    }

    public static void createFactoryConfiguration(final String pid, final String factoryPid,
            final GwtConfigComponent configuration, final Callback<GwtConfigComponent> callback,
            final ErrorCallback<Throwable> errorCallback) {
        ConfigurationOperationsUi.beginDriverAsset("CREATE",pid,factoryPid,operation->{
            EntryClassUi.showWaitModal();
            gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
                @Override public void onFailure(Throwable ex) {
                    EntryClassUi.hideWaitModal();
                    if(errorCallback!=null)errorCallback.onError(ex);
                    ConfigurationOperationsUi.originalFailed(operation.id());
                }
                @Override public void onSuccess(GwtXSRFToken token) {
                    gwtDriverAssetService.createDriverOrAssetConfigurationRecorded(token,operation.id(),factoryPid,pid,
                            configuration,new AsyncCallback<Void>() {
                        @Override public void onFailure(Throwable ex) {
                            EntryClassUi.hideWaitModal();
                            if(errorCallback!=null)errorCallback.onError(ex);
                            ConfigurationOperationsUi.originalFailed(operation.id());
                        }
                        @Override public void onSuccess(Void ignored) {
                            EntryClassUi.hideWaitModal();
                            ConfigurationOperationsUi.originalSucceeded(operation.id(),()->{
                                EntryClassUi.showWaitModal();readCurrentConfiguration(token,pid,callback,errorCallback,0);
                            });
                        }
                    });
                }
            });
        });
    }

    public static void deleteFactoryConfiguration(final GwtConfigComponent baseline, final Callback<Void> callback) {
        ConfigurationOperationsUi.beginDriverAsset("DELETE",baseline.getComponentId(),"",operation->{
            EntryClassUi.showWaitModal();
            gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
                @Override public void onFailure(Throwable ex) {
                    EntryClassUi.hideWaitModal();ConfigurationOperationsUi.originalFailed(operation.id());
                }
                @Override public void onSuccess(GwtXSRFToken token) {
                    gwtDriverAssetService.deleteDriverOrAssetConfigurationRecorded(token,operation.id(),
                            baseline.getComponentId(),baseline.getConfigurationRevision(),new AsyncCallback<Void>() {
                        @Override public void onFailure(Throwable ex) {
                            EntryClassUi.hideWaitModal();ConfigurationOperationsUi.originalFailed(operation.id());
                        }
                        @Override public void onSuccess(Void ignored) {
                            EntryClassUi.hideWaitModal();
                            ConfigurationOperationsUi.originalSucceeded(operation.id(),()->callback.onSuccess(null));
                        }
                    });
                }
            });
        });
    }

    public static void readAllChannels(final String assetPid, final Callback<GwtChannelOperationResult> callback) {
        EntryClassUi.showWaitModal();
        gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {

            @Override
            public void onFailure(Throwable ex) {
                EntryClassUi.hideWaitModal();
                FailureHandler.handle(ex);
            }

            @Override
            public void onSuccess(GwtXSRFToken result) {
                gwtDriverAssetService.readAllChannels(result, assetPid, new AsyncCallback<GwtChannelOperationResult>() {

                    @Override
                    public void onFailure(Throwable ex) {
                        EntryClassUi.hideWaitModal();
                        FailureHandler.handle(ex);
                    }

                    @Override
                    public void onSuccess(GwtChannelOperationResult result) {
                        EntryClassUi.hideWaitModal();
                        callback.onSuccess(result);
                    }
                });
            }
        });
    }

    public static void createNewDriver(final String factoryPid, final String pid, String name, String desc,
            final Callback<GwtConfigComponent> callback, final ErrorCallback<Throwable> errorCallback) {
        ConfigurationOperationsUi.beginDriverAsset("CREATE",pid,factoryPid,operation->{
            EntryClassUi.showWaitModal();
            gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
                @Override public void onFailure(Throwable ex) {
                    EntryClassUi.hideWaitModal();if(errorCallback!=null)errorCallback.onError(ex);
                    ConfigurationOperationsUi.originalFailed(operation.id());
                }
                @Override public void onSuccess(GwtXSRFToken token) {
                    gwtDriverAssetService.createDriverOrAssetConfigurationRecorded(token,operation.id(),factoryPid,pid,
                            name,desc,new AsyncCallback<Void>() {
                        @Override public void onFailure(Throwable ex) {
                            EntryClassUi.hideWaitModal();if(errorCallback!=null)errorCallback.onError(ex);
                            ConfigurationOperationsUi.originalFailed(operation.id());
                        }
                        @Override public void onSuccess(Void ignored) {
                            EntryClassUi.hideWaitModal();ConfigurationOperationsUi.originalSucceeded(operation.id(),
                                    ()->readCreatedDriverDescriptor(pid,callback,errorCallback));
                        }
                    });
                }
            });
        });
    }

    private static void readCreatedDriverDescriptor(String pid,Callback<GwtConfigComponent> callback,
            ErrorCallback<Throwable> errorCallback) {
        EntryClassUi.showWaitModal();
        gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {
            @Override public void onFailure(Throwable ex) {
                EntryClassUi.hideWaitModal();if(errorCallback!=null)errorCallback.onError(ex);FailureHandler.handle(ex);
            }
            @Override public void onSuccess(GwtXSRFToken token) {
                gwtDriverAssetService.getChannelDescriptor(token,pid,new AsyncCallback<GwtConfigComponent>() {
                    @Override public void onFailure(Throwable ex) {
                        EntryClassUi.hideWaitModal();if(errorCallback!=null)errorCallback.onError(ex);FailureHandler.handle(ex);
                    }
                    @Override public void onSuccess(GwtConfigComponent result) {
                        EntryClassUi.hideWaitModal();callback.onSuccess(result);
                    }
                });
            }
        });
    }

    public static void write(final String assetPid, final List<GwtChannelRecord> records,
            final Callback<GwtChannelOperationResult> callback) {
        EntryClassUi.showWaitModal();
        gwtXSRFService.generateSecurityToken(new AsyncCallback<GwtXSRFToken>() {

            @Override
            public void onFailure(Throwable ex) {
                EntryClassUi.hideWaitModal();
                FailureHandler.handle(ex);
            }

            @Override
            public void onSuccess(GwtXSRFToken result) {
                gwtDriverAssetService.write(result, assetPid, records, new AsyncCallback<GwtChannelOperationResult>() {

                    @Override
                    public void onFailure(Throwable ex) {
                        EntryClassUi.hideWaitModal();
                        FailureHandler.handle(ex);
                    }

                    @Override
                    public void onSuccess(final GwtChannelOperationResult result) {
                        EntryClassUi.hideWaitModal();
                        callback.onSuccess(result);
                    }
                });
            }
        });
    }

    public static interface Callback<T> {

        public void onSuccess(T result);
    }

    public static interface ErrorCallback<T extends Throwable> {

        public void onError(T result);
    }
}
