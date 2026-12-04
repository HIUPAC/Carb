// Visibility overrides are stored separately by the renderer. Only the provider
// can declare a discovered model deprecated.
export function defaultModelVisibility(choices) {
  const hidden = new Set();
  for (const choice of choices) {
    if (choice.model.deprecated === true && !choice.model.isDefault) hidden.add(choice.key);
  }
  return { hidden, supersededBy: new Map() };
}

export function connectionModels(models, savedDefault) {
  if (!savedDefault) return models;
  const listed = models.some(model => model.id === savedDefault);
  const rows = models.map(model => ({ ...model, isDefault: model.id === savedDefault }));
  if (!listed) {
    rows.push({
      id: savedDefault, displayName: savedDefault, isDefault: true,
      reasoningEfforts: ['auto', 'low', 'medium', 'high'], defaultReasoningEffort: 'auto', serviceTiers: []
    });
  }
  return rows;
}

// Relisting an individual source later (e.g. a provider notification) can use
// its normal cache policy again after the user's explicit refresh.
export function catalogModelRequest(transport, forceRefresh) {
  const refreshed = new Set();
  return params => {
    const source = JSON.stringify([params.provider, params.agent, params.accountId, params.connectionId]);
    const refresh = forceRefresh && !refreshed.has(source);
    refreshed.add(source);
    if (params.provider === 'api' && params.connectionId) {
      const query = { connectionId: params.connectionId };
      if (!refresh) query.preferCached = true;
      return transport.request('connections.models', query);
    }
    return transport.request('models.list', refresh ? { ...params, refresh: true } : params);
  };
}
