---
repo: facebook/react
fromRef: v18.2.0
toRef: v18.3.0
commitsAnalyzed: 10
model: claude-sonnet-4-5
inputTokens: 427
outputTokens: 405
costUsd: 0.0074
latencyMs: 9497
---

## What's New

### Breaking Changes
- **String refs now show deprecation warnings for all users** - String refs (e.g., `ref="myRef"`) are deprecated and will trigger console warnings. Migrate to callback refs or `createRef()`/`useRef()` instead.
- **Key spread warning enabled in JSX runtime** - Spreading keys from objects in JSX (e.g., `<Component {...props} />` where props contains a `key`) now triggers warnings for all users.
- **Function components with `defaultProps` now warn** - Using `defaultProps` on function components is deprecated. Use default parameter values instead (e.g., `function MyComponent({ value = 'default' })`).

### Deprecations
- **`findDOMNode` is now deprecated** - Add deprecation warning for `ReactDOM.findDOMNode()`. Use refs instead to access DOM nodes.
- **`unmountComponentAtNode` is now deprecated** - Add deprecation warning for `ReactDOM.unmountComponentAtNode()`. Use `root.unmount()` from `createRoot()` instead.
- **`renderToStaticNodeStream` is deprecated** - This server-side rendering API is deprecated. Use modern streaming APIs like `renderToPipeableStream()` instead.
- **ReactDOMTestUtils show deprecation warnings** - Test utilities in `react-dom/test-utils` are deprecated. Migrate to React Testing Library or other modern testing solutions.
- **Legacy context API shows deprecation warnings** - The legacy context API (using `contextTypes` and `getChildContext`) now shows deprecation warnings. Use the modern Context API (`React.createContext()`) instead.

### Other Changes
- Support writing to `this.refs` from userspace for compatibility during migration period.