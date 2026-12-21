// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.operations;

import static org.eclipse.kura.management.local.internal.operations.Operation.*;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.google.gson.JsonObject;
import org.eclipse.kura.container.orchestration.ContainerInstanceDescriptor;
import org.eclipse.kura.container.orchestration.ContainerOrchestrationService;
import org.eclipse.kura.container.orchestration.ContainerState;

/** The general inventory projection omits immutable IDs and framework ownership. */
final class Workloads {
    private Workloads() {}

    record Container(String containerId, String containerName, String containerImage, String containerImageTag,
            ContainerState containerState, boolean frameworkManaged, List<String> ports) {}
    record Image(String imageId, String imageName, String imageTag, String imageArch, String author, long size) {}

    static Container project(ContainerInstanceDescriptor value) {
        var mappings = value.getContainerPorts();
        return new Container(value.getContainerId(), value.getContainerName(), value.getContainerImage(),
                value.getContainerImageTag(), value.getContainerState(), value.isFrameworkManaged(),
                mappings == null ? List.of() : mappings.stream().map(port -> port.getExternalPort() + " → "
                        + port.getInternalPort() + "/" + port.getInternetProtocol()).toList());
    }

    static Object containers(ContainerOrchestrationService provider) {
        if (provider == null) return Map.of("available", false);
        return Map.of("available", true, "containers",
                provider.listContainerDescriptors().stream().map(Workloads::project).toList());
    }

    static Object images(ContainerOrchestrationService provider) {
        if (provider == null) return Map.of("available", false);
        return Map.of("available", true, "images", provider.listImageInstanceDescriptors().stream()
                .map(image -> new Image(image.getImageId(), image.getImageName(), image.getImageTag(),
                        image.getImageArch(), image.getImageAuthor(), image.getImageSize())).toList());
    }

    static Object change(ContainerOrchestrationService provider, JsonObject input) throws Exception {
        String action = id(input, "action");
        String key = id(input, "id");
        String name = id(input, "name");
        if ("delete".equals(action)) {
            keys(input, "action", "id", "name", "tag");
            String tag = id(input, "tag");
            var matches = present(provider).listImageInstanceDescriptors().stream()
                    .filter(image -> key.equals(image.getImageId()) || name.equals(image.getImageName())
                            && tag.equals(image.getImageTag())).toList();
            // A deletion by ID must not silently remove multiple aliases.
            if (matches.size() != 1 || !key.equals(matches.get(0).getImageId())
                    || !name.equals(matches.get(0).getImageName()) || !tag.equals(matches.get(0).getImageTag())) {
                throw new Rejected(409, "CONFLICT");
            }
            if (provider.listContainerDescriptors().stream().anyMatch(container ->
                    name.equals(container.getContainerImage()) && tag.equals(container.getContainerImageTag()))) {
                throw new Rejected(409, "IMAGE_IN_USE");
            }
            provider.deleteImage(key);
        } else {
            keys(input, "action", "id", "name", "state");
            require("stop".equals(action) || "start".equals(action));
            String state = id(input,"state");
            var matches = present(provider).listContainerDescriptors().stream().filter(container ->
                    key.equals(container.getContainerId()) || name.equals(container.getContainerName())).toList();
            if (matches.size() != 1) throw new Rejected(409, "CONFLICT");
            var current = matches.get(0);
            if (!key.equals(current.getContainerId()) || !name.equals(current.getContainerName())
                    || !state.equals(Objects.toString(current.getContainerState(), ""))) throw new Rejected(409, "CONFLICT");
            if (current.isFrameworkManaged()) throw new Rejected(403, "FORBIDDEN");
            if ("stop".equals(action) && current.getContainerState() == ContainerState.ACTIVE) {
                provider.stopContainer(key);
            } else if ("start".equals(action) && (current.getContainerState() == ContainerState.INSTALLED
                    || current.getContainerState() == ContainerState.FAILED)) {
                provider.startContainer(key);
            } else throw new Rejected(409, "CONFLICT");
        }
        return Map.of("accepted", action);
    }
}
