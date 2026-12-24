fn main() {
    let style = slint_build::CompilerConfiguration::new().with_style("fluent".into());
    slint_build::compile_with_config("app.slint", style).expect("Slint UI");
}
