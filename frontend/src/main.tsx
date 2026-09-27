import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { App } from "./app/App";
import { Providers } from "./app/Providers";
import "./shared/styles/tokens.css";
import "./app/styles.css";
import "./shared/styles/material.css";

const root = document.getElementById("root");
if (!root) {
  throw new Error("عنصر التطبيق غير موجود");
}

createRoot(root).render(
  <StrictMode>
    <Providers>
      <App />
    </Providers>
  </StrictMode>,
);
