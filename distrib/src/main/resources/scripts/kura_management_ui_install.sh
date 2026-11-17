#!/bin/bash
#
# Copyright (c) 2026 YOFC IOT and others
#
# This program and the accompanying materials are made
# available under the terms of the Eclipse Public License 2.0
# which is available at https://www.eclipse.org/legal/epl-2.0/
#
# SPDX-License-Identifier: EPL-2.0
#
# Contributors:
#  YOFC IOT
#

set -euo pipefail

STATUS=$1
BASE_DIR=$2
KURA_SYMLINK=$3

[ "${STATUS}" = install ] && [ "${BASE_DIR}" = /opt/eclipse ] && [ "${KURA_SYMLINK}" = kura ] || exit 1

SIBLING_NAME="management-ui"
FRAMEWORK="${BASE_DIR}/${KURA_SYMLINK}/framework"
REGISTRY="${FRAMEWORK}/sibling-install-order"

# Core owns this directory. A legacy registry may be owned by kurad, but a
# sibling installer must never append through a symlink or a multiply linked
# file, then leave the registry writable by the application account.
[ -d "${FRAMEWORK}" ] && [ ! -L "${FRAMEWORK}" ] && [ "$(stat -c '%u' -- "${FRAMEWORK}")" = 0 ] || exit 1
framework_mode=$(stat -c '%a' -- "${FRAMEWORK}")
(( (8#${framework_mode} & 8#022) == 0 )) || exit 1
[ ! -L "${REGISTRY}" ] || exit 1
if [ -e "${REGISTRY}" ]; then
    [ -f "${REGISTRY}" ] && [ "$(stat -c '%h' -- "${REGISTRY}")" = 1 ] || exit 1
    registry_owner=$(stat -c '%u' -- "${REGISTRY}")
    [ "${registry_owner}" = 0 ] || [ "${registry_owner}" = "$(id -u kurad)" ] || exit 1
fi

echo "Installing Kura Management UI addon..."
echo "  Status: ${STATUS}"
echo "  Base directory: ${BASE_DIR}"
echo "  Kura symlink: ${KURA_SYMLINK}"

# Register this sibling in the kura-core install-order registry
if [ -f "${REGISTRY}" ]; then
    if ! grep -qFx "${SIBLING_NAME}" "${REGISTRY}"; then
        echo "  Registering ${SIBLING_NAME} in sibling-install-order"
        echo "${SIBLING_NAME}" >> "${REGISTRY}"
    else
        echo "  ${SIBLING_NAME} already registered in sibling-install-order"
    fi
else
    echo "  Creating sibling-install-order registry"
    echo "${SIBLING_NAME}" > "${REGISTRY}"
fi
chown root:root "${REGISTRY}"
chmod 644 "${REGISTRY}"

echo "Kura Management UI addon installation completed."
