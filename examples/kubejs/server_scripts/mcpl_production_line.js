// Copy into the instance's kubejs/server_scripts directory to replace the default recipe.
ServerEvents.recipes(event => {
  const controller = 'mcpl:production_line'

  event.remove({ id: controller })
  event.shaped(controller, [
    'SCS',
    'CBC',
    'SCS'
  ], {
    S: '#c:ingots/steel',
    C: 'mekanism:basic_control_circuit',
    B: 'mekanism:steel_casing'
  }).id(controller)
})
